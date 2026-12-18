//
//  SharedItemDeleteTests.swift
//  ClearlistTests
//
//  Deletes on shared lists end to end (simplify run B7: IOS-T10, IOS-T11): an item's tombstone queued, persisted and
//  sent exactly once, and a reply that changed no row resolved by reading the row; a shared list, a trip or a stop
//  deleted on this device, which tombstones exactly the rows it must (an owner's stop once, even offline; a trip's
//  root and its own plans; nothing for a member). A real `SharedListSyncEngine` on TB2's `TreeDevice` (an in-memory
//  store, the `TreeServer` transport, no socket); deletes are answered through `TreeServer.intercept`
//  (`answersDeletes`) as PostgREST and the item policies (20260611111837 §5) answer them. No network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

/// How the server answers this account's deletes, and requests a test holds on their way.
@MainActor
final class DeleteRoutes {
    /// The server no longer lets this account edit the list (a viewer there now): its item PATCHes change no row.
    var refusesItemWrites = false
    /// Statuses to answer a stop's tombstone (`PATCH grocery_lists?id=eq.<id>`) with, in order, by lowercase id; a
    /// 2xx, or none left, lets the server apply it.
    var listDeleteStatuses: [String: [Int]] = [:]
    private var holdsNext: ((URLRequest) -> Bool)?
    private(set) var isHolding = false
    private var hold: CheckedContinuation<Void, Never>?

    /// The next request `matching` is logged, then waits for `release()` before it's answered.
    func holdNext(_ matching: @escaping (URLRequest) -> Bool) { holdsNext = matching }

    func release() {
        isHolding = false
        hold?.resume()
        hold = nil
    }

    /// Waits (bounded) until a request is held.
    func untilHolding() async {
        for _ in 0..<5_000 where !isHolding { try? await Task.sleep(nanoseconds: 1_000_000) }
    }

    fileprivate func pauseIfHeld(_ request: URLRequest) async {
        guard let holdsNext, holdsNext(request) else { return }
        self.holdsNext = nil
        isHolding = true
        await withCheckedContinuation { hold = $0 }
    }
}

extension TreeServer {
    /// Answers deletes (before the routes `intercept` already had, which still answer the rest):
    /// - an item's soft delete (`PATCH list_items?id=eq.` with `deleted_at` alone): an owner or editor changes the row,
    ///   tombstoned or not, and reads its id back; a refused one (`refusesItemWrites`) or a row the server doesn't
    ///   have changes nothing, and still answers 200;
    /// - a list's items' soft delete (`list_id=eq.`, `deleted_at=is.null`): every live row of the list;
    /// - an item's liveness (`GET list_items?id=eq.&select=deleted_at`): the row's `deleted_at`, or no row;
    /// - a stop's tombstone: `listDeleteStatuses`' next status when it isn't a 2xx.
    func answersDeletes(_ routes: DeleteRoutes) {
        let earlier = intercept
        intercept = { [unowned self] request in
            await routes.pauseIfHeld(request)
            if let answer = self.deleteAnswer(request, routes: routes) { return answer }
            return try await earlier?(request)
        }
    }

    private func deleteAnswer(_ request: URLRequest, routes: DeleteRoutes) -> (Data, URLResponse)? {
        guard let url = request.url else { return nil }
        let method = request.httpMethod ?? "GET"
        let table = url.path.replacingOccurrences(of: "/rest/v1/", with: "")
        let query = Dictionary((url.query ?? "").split(separator: "&").map { part -> (String, String) in
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            return (pair[0], pair.count > 1 ? pair[1] : "")
        }, uniquingKeysWith: { first, _ in first })
        func eq(_ key: String) -> String? {
            query[key].flatMap { $0.hasPrefix("eq.") ? String($0.dropFirst(3)).lowercased() : nil }
        }
        let fields = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any] ?? [:]
        func locate(_ id: String) -> (list: String, index: Int)? {
            for (list, rows) in items {
                if let index = rows.firstIndex(where: { ($0["id"] as? String)?.lowercased() == id }) { return (list, index) }
            }
            return nil
        }

        switch (method, table) {
        case ("PATCH", "grocery_lists"):
            guard let id = eq("id"), let status = routes.listDeleteStatuses[id]?.first else { return nil }
            routes.listDeleteStatuses[id]?.removeFirst()
            return (200..<300).contains(status) ? nil : answer(status, ["message": "HTTP \(status)"])
        case ("PATCH", "list_items") where Array(fields.keys) == ["deleted_at"]:
            if let list = eq("list_id") {
                guard !routes.refusesItemWrites else { return answer(200, [[String: Any]]()) }
                for index in (items[list] ?? []).indices where !(items[list]?[index]["deleted_at"] is String) {
                    items[list]?[index]["deleted_at"] = fields["deleted_at"]
                    items[list]?[index]["last_modified_by"] = userID
                }
                return answer(200, [[String: Any]]())
            }
            guard let id = eq("id") else { return nil }
            guard !routes.refusesItemWrites, let row = locate(id) else { return answer(200, [[String: Any]]()) }
            items[row.list]?[row.index]["deleted_at"] = fields["deleted_at"]
            items[row.list]?[row.index]["last_modified_by"] = userID
            return answer(200, [["id": id]])
        case ("GET", "list_items") where query["select"] == "deleted_at":
            guard let id = eq("id"), let row = locate(id) else { return answer(200, [[String: Any]]()) }
            return answer(200, [["deleted_at": items[row.list]?[row.index]["deleted_at"] ?? NSNull()]])
        default:
            return nil
        }
    }

    private func answer(_ status: Int, _ json: Any) -> (Data, URLResponse) {
        let data = (try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8)
        return (data, HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status,
                                      httpVersion: nil, headerFields: nil)!)
    }

    /// The `list_items` row of `id` as the server holds it.
    func itemRow(_ id: UUID) -> [String: Any]? {
        items.values.lazy.compactMap { $0.first { ($0["id"] as? String)?.lowercased() == lower(id) } }.first
    }

    func isItemLive(_ id: UUID) -> Bool { itemRow(id).map { !($0["deleted_at"] is String) } ?? false }
}

extension TreeDevice {
    /// The app relaunched: this engine lets go (as an account transition does: it writes its queues and stops
    /// observing the store), and a new one for the same account and store reads them and configures.
    func relaunch() -> SharedListSyncEngine {
        engine.resetForAccountTransition()
        let next = SharedListSyncEngine(supabase: manager, realtime: RealtimeClient(), connectsRealtime: false)
        next.configure(context: context)
        return next
    }

    func item(_ id: UUID) -> ListItem? {
        (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate<ListItem> { $0.id == id })))?.first
    }
}

@MainActor
@Suite(.serialized) final class SharedItemDeleteTests {
    private let device: TreeDevice
    private let routes = DeleteRoutes()
    private nonisolated let scope: String
    private static let ownerID = "00000000-0000-0000-0000-0000000000a1"

    init() throws {
        device = try TreeDevice()
        scope = device.scope
        device.server.answersDeletes(routes)
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    // MARK: Helpers

    /// "Groceries", this account's copy of a shared list (the owner's, unless this account is it), with Milk and
    /// Bread on it and on the server.
    private func groceries(role: String = "editor", milkID: UUID? = nil, breadID: UUID? = nil)
        -> (list: ClearList, milk: ListItem, bread: ListItem) {
        let owner = role == "owner" ? device.scope : Self.ownerID
        let list = device.sharedList("Groceries", role: role, owner: owner)
        let milk = device.plan("Milk", in: list), bread = device.plan("Bread", in: list)
        if let milkID { milk.id = milkID }
        if let breadID { bread.id = breadID }
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: owner, layout: nil)
        device.server.members[lower(list.id)] = [device.membership("m-me", user: device.scope, role: role, of: list.id)]
        device.server.putItem(milk.id, name: "Milk", in: list.id, by: owner)
        device.server.putItem(bread.id, name: "Bread", in: list.id, by: owner)
        return (list, milk, bread)
    }

    /// This account's copy of the trip Italy: Rome (with the sub-stop Trastevere) and Naples, a plan on each list,
    /// all on the server.
    private func italy(role: String = "owner")
        -> (root: ClearList, rome: ClearList, trastevere: ClearList, naples: ClearList) {
        let owner = role == "owner" ? device.scope : Self.ownerID
        let root = device.trip(role: role, owner: owner)
        let rome = device.stop("Rome", under: root)
        let trastevere = device.stop("Trastevere", under: rome, root: root)
        let naples = device.stop("Naples", under: root)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil, owner: owner)
        for (stop, parent) in [(rome, root), (trastevere, rome), (naples, root)] {
            device.server.put(stop.id, name: stop.name, parent: parent.id, root: root.id, owner: owner)
        }
        for (name, list) in [("Flight", root), ("Colosseum", rome), ("Pizza", trastevere), ("Museum", naples)] {
            let plan = device.plan(name, in: list)
            device.server.putItem(plan.id, name: name, in: list.id, by: owner)
        }
        device.server.members[lower(root.id)] = [device.membership("m-me", user: device.scope, role: role, of: root.id)]
        return (root, rome, trastevere, naples)
    }

    private func key(_ name: String) -> String { "clearlist.coopQueue.\(scope).\(name)" }

    /// The item deletes waiting to be sent, as stored: (item id, list id) pairs in their order.
    private func storedDeletes() -> [[String]] {
        let data = UserDefaults.standard.data(forKey: key("deletes")) ?? Data("[]".utf8)
        let rows = (try? JSONSerialization.jsonObject(with: data)) as? [[String: String]] ?? []
        return rows.map { [$0["itemID"] ?? "", $0["listID"] ?? ""] }
    }

    /// The stored item deletes as their JSON, its keys sorted: `JSONEncoder` writes an object's keys in no fixed order
    /// (two writes of one queue can differ in that alone), so this is the stored format and contents, byte for byte.
    private func storedDeletesJSON() -> String? {
        UserDefaults.standard.data(forKey: key("deletes"))
            .flatMap { try? JSONSerialization.jsonObject(with: $0) }
            .flatMap { try? JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys]) }
            .map { String(decoding: $0, as: UTF8.self) }
    }

    /// The stored journal's deletions: item id → list id.
    private func journalDeletions() -> [String: UUID] {
        UserDefaults.standard.data(forKey: key("itemJournal"))
            .flatMap { try? JSONDecoder().decode(OfflineItemJournal.self, from: $0) }?.deletions ?? [:]
    }

    private func storedUpserts() -> [String] { UserDefaults.standard.stringArray(forKey: key("upserts")) ?? [] }

    /// The stop deletes waiting to be sent, as stored.
    private func storedListDeletes() -> [QueuedListDelete] {
        UserDefaults.standard.data(forKey: key("listDeletes"))
            .flatMap { try? JSONDecoder().decode(ListDeleteQueue.self, from: $0) }?.listDeletes ?? []
    }

    /// The soft deletes of `itemID` sent (`SupabaseManager.softDeleteListItem`).
    private func itemDeletes(_ itemID: UUID) -> Int {
        device.server.count("PATCH /rest/v1/list_items?id=eq.\(itemID.uuidString)&select=id,deleted_at")
    }

    /// The tombstones of the list `listID` sent (`softDeleteListOnly`, `softDeleteList`; a metadata PATCH asks for
    /// a live row).
    private func listDeletes(_ listID: UUID) -> Int {
        device.server.log.filter {
            $0.hasPrefix("PATCH /rest/v1/grocery_lists?id=eq.") && $0.lowercased().contains(lower(listID))
                && !$0.contains("deleted_at=is.null")
        }.count
    }

    private var itemWrites: [String] { device.server.log.filter { !$0.hasPrefix("GET") && $0.contains("/list_items") } }

    private func allLists() -> [ClearList] { (try? device.context.fetch(FetchDescriptor<ClearList>())) ?? [] }
    private func allItems() -> [ListItem] { (try? device.context.fetch(FetchDescriptor<ListItem>())) ?? [] }

    /// Waits until `engine` (this device's) has finished its work, and its queues' write waiting for the next turn
    /// of the main queue (`schedulePersist`) is done.
    private func settle(_ engine: SharedListSyncEngine? = nil) async {
        await (engine ?? device.engine).settle()
        await withCheckedContinuation { done in DispatchQueue.main.async { done.resume() } }
    }

    /// Waits (bounded) until `condition` holds.
    private func until(_ condition: () -> Bool) async {
        for _ in 0..<2_000 where !condition() { try? await Task.sleep(nanoseconds: 1_000_000) }
    }

    /// Lets work a test can't wait for by name (it's behind a held request) run for a while.
    private func pause() async { try? await Task.sleep(nanoseconds: 150_000_000) }

    // MARK: IOS-T10: an item's delete

    /// Deleted offline: the tombstone is stored before any request (the queue and the journal's deletion), the failed
    /// send keeps it, and the save queues no second one. Meanwhile a collaborator's edit of the item doesn't bring it
    /// back. After a relaunch the pull doesn't either, and the tombstone goes exactly once; a later pass sends nothing.
    @Test func offlineDeleteIsQueuedPersistedAndSentOnce() async throws {
        let (list, milk, bread) = groceries()
        try await device.start()
        let milkID = milk.id, breadID = bread.id, listID = list.id
        device.engine.subscribe(to: list)
        await settle()
        device.server.offline = true

        device.engine.itemWillBeDeleted(milk)
        #expect(storedDeletes() == [[milkID.uuidString, listID.uuidString]])
        #expect(journalDeletions() == [milkID.uuidString: listID])
        list.removeItem(milk)
        device.context.delete(milk)
        try device.context.save()
        await settle()
        #expect(storedDeletes() == [[milkID.uuidString, listID.uuidString]])
        #expect(journalDeletions() == [milkID.uuidString: listID])
        #expect(itemDeletes(milkID) == 1)                       // the attempt that failed
        #expect(device.server.count("POST /rest/v1/list_activity") == 1)   // the feed's "deleted", best effort

        var edited = try #require(device.server.itemRow(milkID))
        edited["name"] = "Oat milk"
        edited["updated_at"] = "2026-11-12T11:00:00+00:00"
        device.receive("list_items", .update, record: edited, on: listID)
        await settle()
        #expect(device.item(milkID) == nil)
        device.server.items[lower(listID)] = [edited] + (device.server.items[lower(listID)] ?? []).filter {
            ($0["id"] as? String) != lower(milkID)
        }

        device.server.offline = false
        device.server.clearLog()
        let relaunched = device.relaunch()
        await settle(relaunched)
        #expect(itemDeletes(milkID) == 1)
        #expect(!device.server.isItemLive(milkID) && device.server.isItemLive(breadID))
        #expect(itemWrites == ["PATCH /rest/v1/list_items?id=eq.\(milkID.uuidString)&select=id,deleted_at"])
        #expect(device.item(milkID) == nil && device.item(breadID) != nil)
        #expect(storedDeletes().isEmpty && journalDeletions().isEmpty)

        relaunched.handleScenePhaseActive()
        await settle(relaunched)
        #expect(itemDeletes(milkID) == 1 && device.item(milkID) == nil)
    }

    /// A delete whose request is still on its way isn't sent again by a pass that replays the queues meanwhile.
    @Test func aDeleteOnItsWayIsNotSentAgain() async throws {
        let (list, milk, _) = groceries()
        try await device.start()
        let milkID = milk.id
        routes.holdNext { $0.httpMethod == "PATCH" && $0.url?.query?.contains("id=eq.\(milkID.uuidString)") == true }

        device.engine.itemWillBeDeleted(milk)
        list.removeItem(milk)
        device.context.delete(milk)
        try device.context.save()
        await routes.untilHolding()
        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await until { device.server.count("GET /rest/v1/list_items?list_id=") > 0 }
        await pause()
        #expect(itemDeletes(milkID) == 0)

        routes.release()
        await settle()
        #expect(itemDeletes(milkID) == 0 && !device.server.isItemLive(milkID))
        #expect(storedDeletes().isEmpty && journalDeletions().isEmpty)
    }

    /// A reply that changed no row: the row is read. None (the item never reached the server, or this account can't
    /// read the list any more): there's nothing to delete, so the tombstone goes, and with it nothing more is sent.
    @Test func unmatchedDeleteChecksLivenessThenDrops() async throws {
        let (list, _, _) = groceries()
        let eggs = device.plan("Eggs", in: list)            // never uploaded
        try await device.start()
        let eggsID = eggs.id

        device.engine.itemWillBeDeleted(eggs)
        list.removeItem(eggs)
        device.context.delete(eggs)
        try device.context.save()
        await settle()

        #expect(device.server.log.filter { $0.contains("list_items") || $0.contains("list_shares") } == [
            "PATCH /rest/v1/list_items?id=eq.\(eggsID.uuidString)&select=id,deleted_at",
            "GET /rest/v1/list_items?id=eq.\(eggsID.uuidString)&select=deleted_at",
        ])
        #expect(storedDeletes().isEmpty && journalDeletions().isEmpty)

        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await settle()
        #expect(itemDeletes(eggsID) == 0)
    }

    /// A reply that changed no row of a live item: this account may no longer edit the list. The tombstone stays and
    /// the members are read; while they still say editor it's sent again at the next pass. Once they say viewer the
    /// copy becomes a viewer's, the tombstone goes unsent, and the full pull puts the item back.
    @Test func unappliedDeleteOfALiveItemKeepsItUntilTheRoleSaysOtherwise() async throws {
        let (list, milk, _) = groceries()
        try await device.start()
        let milkID = milk.id, listID = list.id
        routes.refusesItemWrites = true

        device.engine.itemWillBeDeleted(milk)
        list.removeItem(milk)
        device.context.delete(milk)
        try device.context.save()
        await settle()
        #expect(device.server.log.filter { $0.contains("list_items") || $0.contains("list_shares") } == [
            "PATCH /rest/v1/list_items?id=eq.\(milkID.uuidString)&select=id,deleted_at",
            "GET /rest/v1/list_items?id=eq.\(milkID.uuidString)&select=deleted_at",
            "GET /rest/v1/list_shares?list_id=eq.\(listID.uuidString)&order=joined_at.asc&select=*",
        ])
        #expect(storedDeletes() == [[milkID.uuidString, listID.uuidString]])
        #expect(list.shareRole == "editor" && device.server.isItemLive(milkID))

        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await settle()
        #expect(itemDeletes(milkID) == 1 && storedDeletes() == [[milkID.uuidString, listID.uuidString]])
        #expect(device.item(milkID) == nil)                     // the pass's pull kept it deleted

        device.server.members[lower(listID)] = [device.membership("m-me", user: device.scope, role: "viewer", of: listID)]
        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await settle()
        #expect(itemDeletes(milkID) == 1 && list.shareRole == "viewer")
        #expect(storedDeletes().isEmpty && journalDeletions().isEmpty)

        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await settle()
        #expect(itemDeletes(milkID) == 0)
        #expect(device.item(milkID)?.list?.id == listID && device.server.isItemLive(milkID))
    }

    /// A viewer can't delete for everyone: nothing is sent or queued, and the next full pull puts the item back.
    @Test func viewerDeleteSendsNoTombstone() async throws {
        let (list, milk, _) = groceries(role: "viewer")
        try await device.start()
        let milkID = milk.id, listID = list.id

        device.engine.itemWillBeDeleted(milk)
        list.removeItem(milk)
        device.context.delete(milk)
        try device.context.save()
        await settle()
        #expect(device.server.log.isEmpty && storedDeletes().isEmpty && journalDeletions().isEmpty)

        device.engine.handleScenePhaseActive()
        await settle()
        #expect(device.server.writes.isEmpty)
        #expect(device.item(milkID)?.list?.id == listID)
    }

    /// An item taken off its list first (an undo window) is deleted for the list it's given. Its unsent edit goes
    /// with it: only the tombstone is sent, never the edit.
    @Test func anOrphanedItemsDeleteGoesForItsListAndDropsItsUnsentEdit() async throws {
        let (list, milk, _) = groceries()
        try await device.start()
        let milkID = milk.id, listID = list.id
        device.server.offline = true
        milk.name = "Oat milk"
        device.engine.pushItem(milk, listID: listID)
        await settle()
        #expect(device.engine.hasUnsentItems(in: listID) && storedUpserts() == [milkID.uuidString])

        list.removeItem(milk)
        device.engine.itemWillBeDeleted(milk, from: list)
        #expect(!device.engine.hasUnsentItems(in: listID) && storedUpserts().isEmpty)
        #expect(storedDeletes() == [[milkID.uuidString, listID.uuidString]])
        device.context.delete(milk)
        try device.context.save()
        await settle()

        device.server.offline = false
        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await settle()
        #expect(itemWrites == ["PATCH /rest/v1/list_items?id=eq.\(milkID.uuidString)&select=id,deleted_at"])
        #expect(device.server.itemRow(milkID)?["name"] as? String == "Milk" && !device.server.isItemLive(milkID))
        #expect(storedDeletes().isEmpty && storedUpserts().isEmpty)
    }

    /// An item deleted while its insert is on its way: the tombstone waits for the insert, so the late insert can't
    /// bring the row back after it.
    @Test func aDeleteWaitsForTheItemsInsert() async throws {
        let (list, _, _) = groceries()
        try await device.start()
        await device.manager.loadMyDisplayName()
        let eggs = device.plan("Eggs", in: list)
        let eggsID = eggs.id
        try device.context.save()
        routes.holdNext { $0.httpMethod == "POST" && $0.url?.path == "/rest/v1/list_items" }
        device.engine.itemAdded(eggs, in: list)
        await routes.untilHolding()

        device.engine.itemWillBeDeleted(eggs)
        list.removeItem(eggs)
        device.context.delete(eggs)
        try device.context.save()
        await pause()
        #expect(itemDeletes(eggsID) == 0)

        routes.release()
        await settle()
        #expect(itemWrites == ["POST /rest/v1/list_items?", "PATCH /rest/v1/list_items?id=eq.\(eggsID.uuidString)&select=id,deleted_at"])
        #expect(device.server.itemRow(eggsID) != nil && !device.server.isItemLive(eggsID))
        #expect(storedDeletes().isEmpty)
    }

    /// An item deleted without the hook (another screen's save) is tombstoned from the save: once, stored before the
    /// request, sent once.
    @Test func aDeleteSeenOnlyBySaveIsQueuedAndSentOnce() async throws {
        let (list, milk, bread) = groceries()
        try await device.start()
        let milkID = milk.id, breadID = bread.id, listID = list.id
        device.server.offline = true

        list.removeItem(milk)
        device.context.delete(milk)
        try device.context.save()
        await settle()
        #expect(storedDeletes() == [[milkID.uuidString, listID.uuidString]])

        device.server.offline = false
        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await settle()
        device.engine.handleScenePhaseActive()
        await settle()
        #expect(itemWrites == ["PATCH /rest/v1/list_items?id=eq.\(milkID.uuidString)&select=id,deleted_at"])
        #expect(!device.server.isItemLive(milkID) && device.server.isItemLive(breadID) && storedDeletes().isEmpty)
    }

    /// The queues are stored in their order and format (`[QueuedDelete]` as JSON objects of exactly `itemID` and
    /// `listID`, the upserts as a string array) and a relaunch reads and writes them back unchanged. Then a pull that brings a collaborator's tombstone drops
    /// that item's unsent edit, the other edit goes as a field PATCH, and each tombstone goes once, in order.
    @Test func queuesKeepTheirOrderAndFormatAcrossARelaunch() async throws {
        // Fixed ids, so insertion order (C, A and B, D) is the reverse of sorted order (A, C and D, B).
        let (list, a, b) = groceries(milkID: UUID(uuidString: "00000000-0000-0000-0000-00000000000A")!,
                                     breadID: UUID(uuidString: "BBBBBBBB-0000-0000-0000-00000000000B")!)
        let c = device.plan("C", in: list), d = device.plan("D", in: list)
        c.id = UUID(uuidString: "FFFFFFFF-0000-0000-0000-00000000000C")!
        d.id = UUID(uuidString: "11111111-0000-0000-0000-00000000000D")!
        for item in [c, d] { device.server.putItem(item.id, name: item.name, in: list.id, by: Self.ownerID) }
        device.server.answersItemPatches()
        device.server.answersDeletes(routes)               // before the item PATCHes, as the init's was
        try await device.start()
        let listID = list.id, ids = (a: a.id, b: b.id, c: c.id, d: d.id)
        device.server.offline = true

        for (item, name) in [(c, "C2"), (a, "A2"), (d, "D2")] {
            item.name = name
            device.engine.pushItem(item, listID: listID)
        }
        for item in [b, d] {
            device.engine.itemWillBeDeleted(item)
            list.removeItem(item)
            device.context.delete(item)
        }
        try device.context.save()
        await settle()

        let deletes = "[{\"itemID\":\"\(ids.b.uuidString)\",\"listID\":\"\(listID.uuidString)\"},"
            + "{\"itemID\":\"\(ids.d.uuidString)\",\"listID\":\"\(listID.uuidString)\"}]"
        #expect(storedDeletesJSON() == deletes)
        #expect(storedUpserts() == [ids.c.uuidString, ids.a.uuidString])

        let relaunched = device.relaunch()
        await settle(relaunched)
        #expect(storedDeletesJSON() == deletes)
        #expect(storedUpserts() == [ids.c.uuidString, ids.a.uuidString])
        #expect(Set(journalDeletions().keys) == [ids.b.uuidString, ids.d.uuidString])

        for index in device.server.items[lower(listID)]!.indices
        where device.server.items[lower(listID)]![index]["id"] as? String == lower(ids.a) {
            device.server.items[lower(listID)]![index]["deleted_at"] = "2026-11-12T11:00:00+00:00"
        }
        device.server.offline = false
        device.server.clearLog()
        relaunched.handleScenePhaseActive()
        await settle(relaunched)
        #expect(itemWrites == [
            "PATCH /rest/v1/list_items?id=eq.\(ids.b.uuidString)&select=id,deleted_at",
            "PATCH /rest/v1/list_items?id=eq.\(ids.d.uuidString)&select=id,deleted_at",
            "PATCH /rest/v1/list_items?id=eq.\(ids.c.uuidString)&deleted_at=is.null&select=id",
        ])
        #expect(device.server.itemPatches.last.map { $0 as NSDictionary } == ["name": "C2"])
        #expect(device.item(ids.a) == nil && device.item(ids.b) == nil && device.item(ids.d) == nil)
        #expect(device.item(ids.c)?.name == "C2")
        #expect(storedDeletes().isEmpty && storedUpserts().isEmpty && journalDeletions().isEmpty)
    }

    // MARK: IOS-T11: deleting a shared list, a trip or a stop

    /// The owner deletes a stop offline: one tombstone for the stop (the server deletes its sub-stop and every plan
    /// below it), stored before any request, none for its items, and kept while offline. After a relaunch it goes
    /// once, with its instant; nothing else is tombstoned, then or later. Deleting the whole trip offline can't
    /// stop sharing it: that fails, changing nothing.
    @Test func ownerDeleteTombstonesOnceEvenOffline() async throws {
        let (root, rome, trastevere, naples) = italy()
        try await device.start()
        let rootID = root.id, romeID = rome.id, subID = trastevere.id, naplesID = naples.id
        let romePlans = (rome.items + trastevere.items).map(\.id)
        device.server.offline = true

        try await device.engine.deleteList(rome)
        let queued = storedListDeletes()
        #expect(queued.map(\.listID) == [lower(romeID)])
        try device.context.save()
        await settle()
        #expect(storedListDeletes() == queued && storedDeletes().isEmpty && journalDeletions().isEmpty)
        #expect(device.list(romeID) == nil && device.list(subID) == nil && romePlans.allSatisfy { device.item($0) == nil })
        #expect(device.list(rootID) != nil && device.list(naplesID) != nil)

        do {
            try await device.engine.deleteList(root)
            Issue.record("A trip was deleted offline")
        } catch SharedListError.stopSharingFailed {}
        #expect(root.isSharedRemotely && root.shareRole == "owner" && device.list(naplesID)?.isSharedRemotely == true)
        #expect(storedListDeletes() == queued && storedDeletes().isEmpty)

        device.server.offline = false
        device.server.clearLog()
        let relaunched = device.relaunch()
        await settle(relaunched)
        #expect(listDeletes(romeID) == 1)
        let body = device.server.writes.compactMap { $0.body as? [String: Any] }.first { Array($0.keys) == ["deleted_at"] }
        #expect(body.map { $0 as NSDictionary } == ["deleted_at": queued[0].deletedAt])
        #expect(!device.server.isLive(romeID) && device.server.isLive(rootID) && device.server.isLive(naplesID))
        #expect(itemWrites.isEmpty && storedListDeletes().isEmpty)

        relaunched.handleScenePhaseActive()
        await settle(relaunched)
        #expect(listDeletes(romeID) == 1 && listDeletes(rootID) == 0 && listDeletes(naplesID) == 0 && itemWrites.isEmpty)
        #expect(device.list(romeID) == nil && device.list(subID) == nil)
    }

    /// The owner deletes the trip: the share is torn down, then its root's row and its own plans are tombstoned (the
    /// server deletes every stop and their plans); no stop or item is tombstoned by id, nothing is queued, and every
    /// list and plan leaves this device.
    @Test func tripDeleteRemovesStopsWithoutItemTombstones() async throws {
        let (root, _, _, _) = italy()
        try await device.start()
        let rootID = root.id
        let flightID = try #require(root.items.first?.id)

        try await device.engine.deleteList(root)
        try device.context.save()
        await settle()

        #expect(device.server.log == [
            "DELETE /rest/v1/share_invites?list_id=eq.\(rootID.uuidString)",
            "DELETE /rest/v1/list_shares?list_id=eq.\(rootID.uuidString)",
            "PATCH /rest/v1/grocery_lists?id=eq.\(rootID.uuidString)",
            "PATCH /rest/v1/list_items?list_id=eq.\(rootID.uuidString)&deleted_at=is.null",
        ])
        #expect(!device.server.isLive(rootID) && !device.server.isItemLive(flightID))
        #expect(allLists().isEmpty && allItems().isEmpty)
        #expect(storedDeletes().isEmpty && journalDeletions().isEmpty && storedListDeletes().isEmpty)
    }

    /// A member's delete leaves: the "left" entry and their own membership row go, nothing is tombstoned, and the
    /// trip leaves this device. A member can't delete one stop. A revoked copy is forgotten with no request.
    @Test func aMembersDeleteTombstonesNothing() async throws {
        let (root, rome, _, _) = italy(role: "editor")
        let old = device.sharedList("Old shop", role: "revoked", owner: Self.ownerID)
        _ = device.plan("Tea", in: old)
        try await device.start()
        let rootID = root.id, romeID = rome.id

        do {
            try await device.engine.deleteList(rome)
            Issue.record("A member deleted a stop")
        } catch SharedListError.notConfigured {}
        #expect(device.list(romeID) != nil && device.server.log.isEmpty)

        try await device.engine.deleteList(old)
        try device.context.save()
        #expect(device.server.log.isEmpty && device.lists(named: "Old shop").isEmpty)

        try await device.engine.deleteList(root)
        try device.context.save()
        await settle()
        #expect(device.server.log == [
            "POST /rest/v1/list_activity?",
            "DELETE /rest/v1/list_shares?list_id=eq.\(rootID.uuidString)&user_id=eq.\(device.scope)",
        ])
        #expect((device.server.writes.first?.body as? [String: Any])?["action"] as? String == "left")
        #expect(allLists().isEmpty && allItems().isEmpty)
        #expect(device.server.isLive(rootID) && device.server.isLive(romeID))
        #expect(storedDeletes().isEmpty && journalDeletions().isEmpty && storedListDeletes().isEmpty)
    }

    /// A stop's tombstone that failed (503) stays queued and goes again at the next pass, once even while that pass
    /// meets it still on its way; one the server refuses (403: no longer ours) is dropped, never retried.
    @Test func aStopsTombstoneIsRetriedOnceAndARefusedOneDropped() async throws {
        let (_, rome, _, naples) = italy()
        try await device.start()
        let romeID = rome.id, naplesID = naples.id
        routes.listDeleteStatuses = [lower(romeID): [503], lower(naplesID): [403]]

        try await device.engine.deleteList(rome)
        try await device.engine.deleteList(naples)
        try device.context.save()
        await settle()
        #expect(listDeletes(romeID) == 1 && listDeletes(naplesID) == 1)
        #expect(storedListDeletes().map(\.listID) == [lower(romeID)])

        routes.holdNext { $0.httpMethod == "PATCH" && $0.url?.query == "id=eq.\(lower(romeID))" }
        device.engine.handleScenePhaseActive()
        await routes.untilHolding()
        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await until { device.server.treeFetches > 0 }
        await pause()
        routes.release()
        await settle()
        #expect(listDeletes(romeID) == 0 && listDeletes(naplesID) == 0)
        #expect(!device.server.isLive(romeID) && device.server.isLive(naplesID) && storedListDeletes().isEmpty)

        device.server.clearLog()
        device.engine.handleScenePhaseActive()
        await settle()
        #expect(listDeletes(romeID) == 0 && listDeletes(naplesID) == 0)
    }

    // MARK: The engine's leases (IOS-S06 keeps these)

    /// Under a lease the account has moved past (an operation of an account generation that ended), every entry point
    /// stops before its first request: those that check the lease throw `CancellationError`, the others return. The
    /// enclosing operation's lease is the one checked, never the account's current one.
    @Test func aSupersededLeaseStopsEveryEntryPointBeforeItsFirstRequest() async throws {
        let (list, _, _) = groceries(role: "owner")
        let personal = ClearList(name: "Personal")
        personal.backupAccountScope = device.scope
        device.context.insert(personal)
        let (root, rome, _, _) = italy()
        try await device.start()
        let member = ListShareMember(id: "m-sam", listId: lower(list.id), userId: Self.ownerID, role: "editor", displayName: "Sam")
        let invite = ShareInvite(id: UUID().uuidString.lowercased(), listId: lower(list.id), role: "editor",
                                 expiresAt: "2099-01-01T00:00:00Z")
        let engine = device.engine
        let checked: [(String, () async throws -> Void)] = [
            ("shareList", { _ = try await engine.shareList(personal) }),
            ("createInvite", { _ = try await engine.createInvite(for: list, role: "editor") }),
            ("joinList", { _ = try await engine.joinList(token: "token") }),
            ("leaveList", { try await engine.leaveList(list) }),
            ("stopSharing", { try await engine.stopSharing(list) }),
            ("deleteList", { try await engine.deleteList(rome) }),
            ("removeMember", { try await engine.removeMember(member, from: list) }),
            ("updateRole", { try await engine.updateRole(of: member, to: "viewer", in: list) }),
            ("refreshInvites", { _ = try await engine.refreshInvites(for: list) }),
            ("revokeInvite", { try await engine.revokeInvite(invite) }),
            ("moveStopOutOfSharedTrip", { try await engine.moveStopOutOfSharedTrip(rome) }),
        ]

        await AccountOperation.$lease.withValue(AccountLease(scope: device.scope, generation: UUID())) {
            for (name, call) in checked {
                do {
                    try await call()
                    Issue.record("\(name) ran under a superseded lease")
                } catch is CancellationError {
                } catch {
                    Issue.record("\(name): \(error)")
                }
            }
            do { try await engine.refreshMembers(listID: list.id) } catch { Issue.record("refreshMembers: \(error)") }
            await engine.refreshActivity(listID: list.id)
            await engine.reconcileUnit(root.id)
        }
        await settle(engine)

        #expect(device.server.log.isEmpty)
        #expect(list.isSharedRemotely && list.shareRole == "owner" && !personal.isSharedRemotely)
        #expect(device.list(rome.id)?.parentListID == root.id)
    }

    /// Started with no enclosing lease (as the UI starts it), `joinList` binds the account's current lease. Its
    /// profile read is in flight when the account moves on, so the lease it holds is superseded and the invite is
    /// never accepted (it would be accepted for the next account).
    @Test func aCallFromTheUIHoldsTheLeaseOfItsAccountGeneration() async throws {
        try await device.start()
        #expect(AccountOperation.lease == nil)
        routes.holdNext { $0.url?.path.hasSuffix("/clearlist_profiles") == true }
        let engine = device.engine
        let join = Task { try await engine.joinList(token: "token") }
        await routes.untilHolding()
        #expect(routes.isHolding)
        device.manager.startNewAccountGenerationForTesting()
        routes.release()

        do {
            _ = try await join.value
            Issue.record("joinList went on under a superseded lease")
        } catch is CancellationError {
        } catch {
            Issue.record("joinList: \(error)")
        }
        await settle(engine)
        #expect(device.server.count("POST /rest/v1/rpc/accept_invite") == 0)
    }

    /// With no enclosing lease, a leased entry point's requests carry the lease the account has at the call.
    @Test func anUnleasedEntryPointsRequestsCarryTheAccountsCurrentLease() async throws {
        let (list, _, _) = groceries(role: "owner")
        try await device.start()
        let seen = LeaseLog()
        let earlier = device.server.intercept
        device.server.intercept = { request in
            seen.leases.append(AccountOperation.lease)
            return try await earlier?(request)
        }
        let expected = device.manager.accountLease
        try await device.engine.refreshMembers(listID: list.id)
        #expect(!seen.leases.isEmpty)
        #expect(seen.leases.allSatisfy { $0 == expected })
    }
}

@MainActor
private final class LeaseLog { var leases: [AccountLease?] = [] }

/// `QueuedItemIDs` (IOS-E05): the upsert queue keeps the order it's stored in, an older store's duplicates included,
/// and looks ids up, adds and removes them as a set does.
@MainActor
@Suite struct QueuedItemIDsTests {
    @Test func keepsItsOrderWithASetsLookups() {
        var queue = QueuedItemIDs(["C", "A", "C", "D"])
        #expect(queue.ordered == ["C", "A", "C", "D"] && queue.contains("C") && !queue.contains("B"))
        queue.append("A")
        queue.append("B")
        #expect(queue.ordered == ["C", "A", "C", "D", "B"])
        queue.remove("C")
        queue.remove("X")
        #expect(queue.ordered == ["A", "D", "B"] && !queue.contains("C"))
        queue.remove(["D", "Y"])
        queue.remove(Set<String>())
        #expect(queue.ordered == ["A", "B"] && !queue.contains("D") && queue.contains("B"))
        queue.append("C")
        #expect(queue.ordered == ["A", "B", "C"] && QueuedItemIDs().ordered.isEmpty)
    }
}
