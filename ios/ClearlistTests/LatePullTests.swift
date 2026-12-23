//
//  LatePullTests.swift
//  ClearlistTests
//
//  A pull asked for before something this device knows, and answered after it, undoes none of it: an edit, a delete or
//  an insert the server acknowledged meanwhile, a live row, a list's rename. The rows it passes over come with the next
//  pull, another member's later change with them. A real `SharedListSyncEngine` on `TreeDevice` (an in-memory store,
//  the `TreeServer` transport); no network. Android: `SharedListSyncEngineReconcileTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

@MainActor
@Suite(.serialized) final class LatePullTests {
    private static let otherID = "00000000-0000-4000-8000-00000000005a"
    private let device: TreeDevice
    private nonisolated let scope: String
    /// The next request this matches is answered from the server as it is now, but only once released.
    private var holdsNext: ((URLRequest) -> Bool)?
    private var hold: CheckedContinuation<Void, Never>?
    private var cursor: SharedPullCursor { SharedPullCursor(defaults: .standard, scope: scope) }

    init() throws {
        device = try TreeDevice()
        scope = device.scope
        device.server.answersItemPatches()
        let earlier = device.server.intercept
        device.server.intercept = { [unowned self] request in
            guard let holdsNext, holdsNext(request) else { return try await earlier?(request) }
            self.holdsNext = nil
            let answer = try await device.server.handle(request)
            await withCheckedContinuation { self.hold = $0 }
            return answer
        }
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    // MARK: Helpers

    /// "Groceries", shared by someone else, with these items on it here and on the server.
    private func groceries(_ names: String...) -> (list: ClearList, items: [ListItem]) {
        let list = device.sharedList("Groceries", role: "editor", owner: Self.otherID)
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: Self.otherID, layout: nil)
        device.server.members[lower(list.id)] = [device.membership("m-me", user: scope, role: "editor", of: list.id)]
        return (list, names.map { device.plan($0, in: list) })
    }

    private func row(_ item: ListItem, in list: ClearList, at seconds: Int, name: String? = nil, isChecked: Bool = false,
                     quantity: Double = 1) -> [String: Any] {
        ["id": lower(item.id), "list_id": lower(list.id), "name": name ?? item.name, "emoji": item.emoji, "quantity": quantity,
         "unit": item.unit, "category": item.category.rawValue, "sort_order": item.sortOrder, "is_checked": isChecked,
         "updated_at": String(format: "2026-11-12T10:00:%02d+00:00", seconds), "last_modified_by": Self.otherID]
    }

    private func time(_ seconds: Int) -> Date? { SupabaseTimestamp.parse(String(format: "2026-11-12T10:00:%02d+00:00", seconds)) }

    /// Pulls `list` with the answer to its first `path` request held, runs `meanwhile`, then lets the answer arrive.
    private func latePull(_ list: ClearList, holding path: String, meanwhile: () async throws -> Void) async throws {
        let listID = list.id
        holdsNext = { $0.httpMethod == "GET" && $0.url?.path == path && $0.url?.query?.contains(listID.uuidString) == true }
        let pull = Task { await device.engine.reconcileUnit(listID) }
        for _ in 0..<5_000 where hold == nil { try? await Task.sleep(nanoseconds: 1_000_000) }
        let held = try #require(hold)
        try await meanwhile()
        held.resume()
        await pull.value
        await device.engine.settle()
    }

    // MARK: Tests

    @Test func anEditSentDuringAPullIsKeptAndItsRowComesWithTheNextPull() async throws {
        let (list, items) = groceries("Milk", "Bread", "Eggs")
        let (milk, bread, eggs) = (items[0], items[1], items[2])
        try await device.start()
        cursor.advance(list.id, to: try #require(time(0)))
        device.server.items[lower(list.id)] = [row(bread, in: list, at: 1, name: "Rye bread"), row(milk, in: list, at: 5),
                                               row(eggs, in: list, at: 7, name: "Six eggs")]
        try await latePull(list, holding: "/rest/v1/list_items") {
            milk.isChecked = true
            milk.quantity = 3
            device.engine.pushItem(milk, listID: list.id)
            await settleWrites { self.device.server.itemPatches.count == 1 && !self.device.engine.hasUnsentItems(in: list.id) }
            device.server.failsItemPulls = true   // the pull it asks for at once
        }
        #expect(milk.isChecked && milk.quantity == 3)
        // The other rows are applied, and the cursor waits before the one passed over.
        #expect(bread.name == "Rye bread" && eggs.name == "Six eggs")
        #expect(cursor.lastSync(for: list.id) == time(1))

        // Another member's change after ours still wins.
        device.server.failsItemPulls = false
        device.server.items[lower(list.id)] = [row(milk, in: list, at: 9, name: "Oat milk", quantity: 3)]
        await device.engine.reconcileUnit(list.id)
        await device.engine.settle()
        #expect(milk.name == "Oat milk" && !milk.isChecked)
        #expect(cursor.lastSync(for: list.id) == time(9))
        #expect(device.server.itemPatches.count == 1)   // nothing was sent back
    }

    @Test func aPullThatPassedARowOverAsksAgainAtOnce() async throws {
        let (list, items) = groceries("Milk")
        let milk = items[0]
        try await device.start()
        cursor.advance(list.id, to: try #require(time(0)))
        device.server.items[lower(list.id)] = [row(milk, in: list, at: 5, name: "Oat milk")]
        try await latePull(list, holding: "/rest/v1/list_items") {
            milk.isChecked = true
            device.engine.pushItem(milk, listID: list.id)
            await settleWrites { !self.device.engine.hasUnsentItems(in: list.id) }
            device.server.items[lower(list.id)] = [row(milk, in: list, at: 9, name: "Oat milk", isChecked: true)]
        }
        #expect(milk.name == "Oat milk" && milk.isChecked)
        #expect(cursor.lastSync(for: list.id) == time(9))
    }

    @Test func aDeleteAnInsertAndALiveRowDuringAPullAreKept() async throws {
        let (list, items) = groceries("Milk", "Bread")
        let (milk, bread) = (items[0], items[1])
        let milkID = milk.id
        try await device.start()
        device.engine.subscribe(to: list)
        await device.engine.settle()
        cursor.restart(list.id)
        device.server.items[lower(list.id)] = [row(milk, in: list, at: 1), row(bread, in: list, at: 2)]
        device.server.clearLog()
        try await latePull(list, holding: "/rest/v1/list_items") {
            device.engine.itemWillBeDeleted(milk)
            list.removeItem(milk)
            device.context.delete(milk)
            try device.context.save()
            let added = device.plan("Added", in: list)
            device.engine.pushItem(added, listID: list.id)
            device.receive("list_items", .update, record: row(bread, in: list, at: 3, name: "Rye bread"), on: list.id)
            await settleWrites {
                self.inserts == 1 && !self.device.server.isItemLive(milkID) && !self.device.engine.hasUnsentItems(in: list.id)
            }
            device.server.failsItemPulls = true
        }
        #expect(device.item(milkID) == nil)
        #expect(bread.name == "Rye bread")
        #expect(inserts == 1 && device.server.itemPatches.count == 1)   // the delete's
        #expect(cursor.lastSync(for: list.id) == nil)
    }

    @Test func aRenameSentDuringAPullOfTheListsRowIsKept() async throws {
        let (list, _) = groceries()
        try await device.start()
        try await latePull(list, holding: "/rest/v1/grocery_lists") {
            list.name = "Birthday"
            device.engine.pushListMetadata(list)
            await settleWrites { self.device.server.row(list.id)?["name"] as? String == "Birthday" }
            device.server.lists[lower(list.id)]?["budget"] = 40.0   // another member's, since
        }
        #expect(list.name == "Birthday" && list.budget == 40)

        // Another member's later name still arrives.
        device.server.lists[lower(list.id)]?["name"] = "Surprise"
        await device.engine.reconcileUnit(list.id)
        #expect(list.name == "Surprise")
        #expect(device.server.writes.filter { $0.path == "/rest/v1/grocery_lists" }.count == 1)
    }

    private var inserts: Int { device.server.writes.filter { $0.method == "POST" && $0.path == "/rest/v1/list_items" }.count }

    /// Waits (bounded) for `condition`, then for the replies' bookkeeping (`settle` would wait for a launched pull too).
    private func settleWrites(_ condition: () -> Bool) async {
        for _ in 0..<5_000 where !condition() { try? await Task.sleep(nanoseconds: 1_000_000) }
        try? await Task.sleep(nanoseconds: 50_000_000)
    }
}
