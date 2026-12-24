//
//  TripTreeEngineTests.swift
//  ClearlistTests
//
//  The sync engine's tree glue end to end (holiday plan M5, docs/plans/designs/M5-trips.md §4; the second M5
//  review's S1-S4): a real `SharedListSyncEngine` over an in-memory store, a scripted PostgREST (`TreeServer`,
//  through `SupabaseManager(transport:session:)`) and channels whose events the test delivers itself
//  (`RealtimeChannel.onPostgresChange`, `onJoined`; the client never opens a socket). Each test fails when the
//  engine line it names is deleted. No network. Android ports these under the same names (`core/data`
//  `TripTreeEngineTest`, with `FakeBackend` and the fake socket's `receive`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

/// PostgREST as the tree layer meets it, in memory: `grocery_lists` and `list_items` rows as JSON objects, the
/// tree guard's refusal for chosen ids, and a tree fetch that can be held after it has read its rows (a snapshot
/// older than what happens while it's held).
@MainActor
final class TreeServer {
    let userID: String
    /// `grocery_lists` rows by lowercase id.
    var lists: [String: [String: Any]] = [:]
    /// `list_items` rows by lowercase list id.
    var items: [String: [[String: Any]]] = [:]
    /// Members by lowercase list id (default: this account as owner) and this account's memberships.
    var members: [String: [[String: Any]]] = [:]
    var myShares: [[String: Any]] = []
    /// Ids whose tree upload the guard refuses (HTTP 400, `23514 clearlist_tree:`).
    var refused: Set<String> = []
    /// Ids whose metadata PATCH the guard refuses, with its hint (`has_bills`: a stop with bills stays in its trip).
    var refusedPatches: [String: String] = [:]
    /// Every request fails as if offline.
    var offline = false
    /// Item pulls fail (HTTP 503).
    var failsItemPulls = false
    /// Every request, as "METHOD /rest/v1/table?query".
    private(set) var log: [String] = []
    /// Bodies of writes, in order.
    private(set) var writes: [(method: String, path: String, body: Any)] = []
    /// Answers a request before the server does (nil: the server answers), after it's logged: a test's own
    /// route, as `BillServer.intercept` (`answersItemPatches`).
    var intercept: (@MainActor (URLRequest) async throws -> (Data, URLResponse)?)?
    /// The next tree fetch reads its rows, then waits for `releaseTree()`.
    var holdsNextTreeFetch = false
    private(set) var isHoldingTree = false
    private var treeHold: CheckedContinuation<Void, Never>?

    init(userID: String) { self.userID = userID }

    func clearLog() { log = []; writes = [] }
    func count(_ prefix: String) -> Int { log.filter { $0.hasPrefix(prefix) }.count }
    var treeFetches: Int { log.filter { $0.hasPrefix("GET /rest/v1/grocery_lists?root_list_id=") }.count }

    func releaseTree() {
        isHoldingTree = false
        treeHold?.resume()
        treeHold = nil
    }

    /// A `grocery_lists` row as PostgREST sends it.
    func put(_ id: UUID, name: String, parent: UUID?, root: UUID?, owner: String? = nil, by: String? = nil,
             deleted: Bool = false, layout: String? = TripLayout.itinerary) {
        var row: [String: Any] = ["id": lower(id), "user_id": owner ?? userID, "name": name, "emoji": "🧭",
                                  "list_type": "general", "accent_color_hex": "#2DD4BF",
                                  "updated_at": "2026-11-12T10:00:00.123456+00:00", "last_modified_by": by ?? owner ?? userID]
        row["layout"] = layout ?? NSNull()
        row["parent_list_id"] = parent.map(lower) ?? NSNull()
        row["root_list_id"] = root.map(lower) ?? NSNull()
        row["deleted_at"] = deleted ? "2026-11-12T09:00:00+00:00" : NSNull()
        lists[lower(id)] = row
    }

    /// A plan (`list_items` row) of `list`.
    func putItem(_ id: UUID, name: String, in list: UUID, by: String = "owner") {
        let row: [String: Any] = ["id": lower(id), "list_id": lower(list), "name": name, "quantity": 1, "unit": "each",
                                  "category": "other", "sort_order": 0, "is_checked": false,
                                  "updated_at": "2026-11-12T10:00:01+00:00", "last_modified_by": by]
        items[lower(list), default: []].append(row)
    }

    func string(_ row: [String: Any]?, _ key: String) -> String? { (row?[key] as? String)?.lowercased() }
    func row(_ id: UUID) -> [String: Any]? { lists[lower(id)] }
    func isLive(_ id: UUID) -> Bool { row(id).map { !($0["deleted_at"] is String) } ?? false }

    // MARK: Requests

    func handle(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let url = request.url!
        let method = request.httpMethod ?? "GET"
        let query = url.query ?? ""
        log.append("\(method) \(url.path)?\(query)")
        if offline { throw URLError(.notConnectedToInternet) }
        let params = Dictionary(query.split(separator: "&").map { part -> (String, String) in
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            return (pair[0], pair.count > 1 ? pair[1] : "")
        }, uniquingKeysWith: { first, _ in first })
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) }
        if let body, method != "GET" { writes.append((method, url.path, body)) }
        if let intercept, let answer = try await intercept(request) { return answer }
        let table = url.path.replacingOccurrences(of: "/rest/v1/", with: "")

        switch (method, table) {
        case ("GET", "grocery_lists"):
            if let root = params["root_list_id"]?.dropFirst(3) {
                let known = Self.ids(in: params["or"] ?? "")
                let rows = lists.values.filter { row in
                    string(row, "root_list_id") == String(root)
                        && (!(row["deleted_at"] is String) || known.contains(string(row, "id") ?? ""))
                }.sorted { (string($0, "id") ?? "") < (string($1, "id") ?? "") }
                let page = Array(rows.prefix(TripTreeSync.treePageLimit))
                if holdsNextTreeFetch {
                    holdsNextTreeFetch = false
                    isHoldingTree = true
                    await withCheckedContinuation { treeHold = $0 }
                }
                return reply(200, page)
            }
            if let id = params["id"], id.hasPrefix("eq.") {
                return reply(200, lists[String(id.dropFirst(3)).lowercased()].map { [$0] } ?? [])
            }
            if let ids = params["id"], ids.hasPrefix("in.") {
                return reply(200, Self.ids(in: ids).compactMap { lists[$0] })
            }
            return reply(200, [[String: Any]]())
        case ("POST", "grocery_lists"):
            let rows = body as? [[String: Any]] ?? []
            let ids = rows.compactMap { ($0["id"] as? String)?.lowercased() }
            for row in rows { if let refusal = folderRefusal(row, sentWith: rows) { return refusal } }
            if !refused.isDisjoint(with: ids) {
                return reply(400, ["code": "23514", "message": "clearlist_tree: refused", "hint": "too_deep"])
            }
            let stored = rows.map(store)
            return reply(201, params["select"] == nil ? [[String: Any]]() : stored)
        case ("PATCH", "grocery_lists"):
            guard let id = params["id"].map({ String($0.dropFirst(3)).lowercased() }), var row = lists[id] else {
                return reply(200, [[String: Any]]())
            }
            if let hint = refusedPatches[id] {
                return reply(400, ["code": "23514", "message": "clearlist_tree: a list with bills can't change trips", "hint": hint])
            }
            let fields = body as? [String: Any] ?? [:]
            if let refusal = folderRefusal(fields.merging(["id": id, "layout": fields["layout"] ?? row["layout"] ?? NSNull()]) { $1 }) { return refusal }
            if params["deleted_at"] == "is.null" {   // a metadata PATCH: live rows only
                guard !(row["deleted_at"] is String) else { return reply(200, [[String: Any]]()) }
            }
            for (key, value) in fields { row[key] = value }
            row["last_modified_by"] = userID
            lists[id] = row
            return reply(200, [row])
        case ("GET", "list_items"):
            if failsItemPulls { return reply(503, ["message": "unavailable"]) }
            let list = params["list_id"].map { String($0.dropFirst(3)).lowercased() } ?? ""
            return reply(200, items[list] ?? [])
        case ("POST", "list_items"):
            for row in body as? [[String: Any]] ?? [] {
                guard let list = (row["list_id"] as? String)?.lowercased(), let id = (row["id"] as? String)?.lowercased() else { continue }
                var stored = row
                stored["id"] = id
                stored["updated_at"] = "2026-11-12T10:00:02+00:00"
                stored["last_modified_by"] = userID
                items[list, default: []].removeAll { ($0["id"] as? String)?.lowercased() == id }
                items[list, default: []].append(stored)
            }
            return reply(201, [[String: Any]]())
        case ("GET", "list_shares"):
            if params["user_id"] != nil { return reply(200, myShares) }
            let list = params["list_id"].map { String($0.dropFirst(3)).lowercased() } ?? ""
            return reply(200, members[list] ?? [["id": "row-\(list)", "list_id": list, "user_id": userID, "role": "owner"]])
        case ("POST", "share_invites"):
            let list = (body as? [String: Any])?["list_id"] as? String ?? ""
            return reply(201, [["id": UUID().uuidString.lowercased(), "list_id": list, "role": "editor",
                                "expires_at": "2026-11-19T10:00:00+00:00"]])
        case ("POST", "rpc/clearlist_group_add_list"):
            let sent = body as? [String: Any]
            guard let group = string(sent, "p_group"), let id = string(sent, "p_list"), lists[id] != nil else { return reply(400, [:]) }
            lists[id]?["group_id"] = group
            return reply(200, ["groupId": group, "listId": id, "ownerId": userID, "moved": true])
        case ("POST", "rpc/clearlist_group_remove_list"):
            if let id = string(body as? [String: Any], "p_list") { lists[id]?["group_id"] = NSNull() }
            return reply(200, [String: Any]())
        case ("GET", "clearlist_profiles"):
            return reply(200, [["display_name": "Sam"]])
        default:
            // Memberships, the feed, item PATCHes: accepted, nothing to read back.
            return reply(method == "GET" ? 200 : 201, [[String: Any]]())
        }
    }

    /// `grocery_lists_group_guard` (20261219100000_list_groups.sql): a list goes only into a folder the server has, never
    /// a trip, and from one folder to another only through none.
    private func folderRefusal(_ row: [String: Any], sentWith rows: [[String: Any]] = []) -> (Data, URLResponse)? {
        guard let group = string(row, "group_id"), let id = string(row, "id") else { return nil }
        let held = string(lists[id], "group_id")
        let known = lists[group] ?? rows.first { string($0, "id") == group }
        let hint = string(row, "layout") == TripLayout.itinerary ? "in_group" : held == group ? nil
            : string(known, "layout") != GroupLayout.group ? "not_a_group" : held != nil ? "in_other_group" : nil
        return hint.map { reply(400, ["code": "23514", "message": "clearlist_tree: refused", "hint": $0]) }
    }

    /// An upsert (merge-duplicates): the body's columns over the stored row; a tombstone keeps `deleted_at`.
    private func store(_ body: [String: Any]) -> [String: Any] {
        let id = (body["id"] as? String ?? "").lowercased()
        var row = lists[id] ?? [:]
        for (key, value) in body { row[key] = value }
        row["id"] = id
        row["updated_at"] = "2026-11-12T10:00:03+00:00"
        row["last_modified_by"] = userID
        if row["deleted_at"] == nil { row["deleted_at"] = NSNull() }
        lists[id] = row
        return row
    }

    private static func ids(in filter: String) -> [String] {
        guard let start = filter.range(of: "in.(") else { return [] }
        let rest = filter[start.upperBound...]
        let inner = rest.prefix { $0 != ")" }
        return inner.split(separator: ",").map { $0.lowercased() }
    }

    private func reply(_ status: Int, _ json: Any) -> (Data, URLResponse) {
        let data = (try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8)
        let url = URL(string: "https://example.invalid")!
        return (data, HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil)!)
    }
}

/// One device: an engine, its store and the server, for one account (its own UserDefaults scope).
@MainActor
final class TreeDevice {
    let server: TreeServer
    let realtime = RealtimeClient()
    let manager: SupabaseManager
    let engine: SharedListSyncEngine
    let container: ModelContainer
    let context: ModelContext
    let scope: String

    init() throws {
        scope = UUID().uuidString.lowercased()
        let server = TreeServer(userID: scope)
        self.server = server
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh",
                                      expiresAt: Date().addingTimeInterval(3600), userId: scope)
        manager = SupabaseManager(transport: { try await server.handle($0) }, session: session)
        engine = SharedListSyncEngine(supabase: manager, realtime: realtime, connectsRealtime: false)
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        context = ModelContext(container)
    }

    /// Configures the engine with what's in the store, offline (nothing is pulled), then clears the log.
    func start() async throws {
        try context.save()
        server.offline = true
        engine.configure(context: context)
        await engine.settle()
        server.offline = false
        server.clearLog()
    }

    /// Drops what the engine persisted for `scope` (queues, journals, pull cursors).
    nonisolated static func removeDefaults(scope: String) {
        let defaults = UserDefaults.standard
        for key in defaults.dictionaryRepresentation().keys where key.contains(scope) { defaults.removeObject(forKey: key) }
    }

    // MARK: Lists

    func trip(_ name: String = "Italy", role: String? = "owner", owner: String? = nil) -> ClearList {
        let list = ClearList(name: name, emoji: "🧭", accentColorHex: "#2DD4BF")
        list.layout = TripLayout.itinerary
        list.backupAccountScope = scope
        if let role {
            list.isSharedRemotely = true
            list.sharedAccountScope = scope
            list.shareRole = role
            list.shareOwnerId = owner ?? scope
        }
        context.insert(list)
        return list
    }

    func stop(_ name: String, under parent: ClearList, root: ClearList? = nil) -> ClearList {
        let list = ClearList(name: name, emoji: "🧭")
        list.layout = TripLayout.itinerary
        list.parentListID = parent.id
        list.rootListID = parent.treeRootID
        list.sortOrderInParent = 0
        list.fileUnderTrip()
        TripTreeEdits.inheritSharing(list, from: root ?? parent)
        context.insert(list)
        return list
    }

    func plan(_ name: String, in list: ClearList) -> ListItem {
        let item = ListItem(name: name)
        context.insert(item)
        item.list = list
        return item
    }

    func list(_ id: UUID) -> ClearList? {
        (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate<ClearList> { $0.id == id })))?.first
    }

    func lists(named name: String) -> [ClearList] {
        (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate<ClearList> { $0.name == name }))) ?? []
    }

    func channel(_ rootID: UUID) -> RealtimeChannel { realtime.channel(topic: "realtime:coop:\(lower(rootID))") }

    /// A `grocery_lists` event on `rootID`'s channel, as Realtime sends it.
    func receiveList(_ id: UUID, on rootID: UUID, kind: RealtimePostgresChange.Kind = .insert) {
        channel(rootID).onPostgresChange?(RealtimePostgresChange(kind: kind, table: "grocery_lists",
                                                                 record: server.lists[lower(id)] ?? [:], oldRecord: [:]))
    }

    /// Waits (bounded) until the server holds a tree fetch.
    func untilTreeIsHeld() async {
        for _ in 0..<5_000 where !server.isHoldingTree { try? await Task.sleep(nanoseconds: 1_000_000) }
    }
}

@MainActor
@Suite(.serialized) final class TripTreeEngineTests {
    private let device: TreeDevice
    private nonisolated let scope: String

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    /// Security review 2, F1: a backed-up list's server rows keep quoted words. Moved into a shared trip, its items are cut
    /// before its row moves, and while they don't land nothing moves, a patch of the list included.
    @Test func aBackedUpListMovedIntoASharedTripHasItsItemsCutBeforeItsRowMoves() async throws {
        let root = device.trip()
        let madrid = device.stop("Madrid", under: root)
        let hotel = device.plan("Hotel", in: madrid)
        hotel.factsJSON = #"{"v":1,"fields":[{"id":"f1","label":"Code","kind":"text","text":"4","said":"made-up door code"}]}"#
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        device.server.put(madrid.id, name: "Madrid", parent: nil, root: nil)
        try await device.start()
        var itemsFail = true
        device.server.intercept = { request in
            guard itemsFail, request.httpMethod == "POST", request.url?.path == "/rest/v1/list_items" else { return nil }
            return (Data(), HTTPURLResponse(url: request.url!, statusCode: 503, httpVersion: nil, headerFields: nil)!)
        }
        UniversalColumns.seen()   // the server has the details column
        device.engine.treeListAdded(madrid)
        await device.engine.settle()
        madrid.name = "Madrid weekend"
        try device.context.save()
        try await Task.sleep(for: .milliseconds(600))
        await device.engine.settle()
        #expect(device.server.count("POST /rest/v1/grocery_lists") == 0)
        #expect(device.server.count("PATCH /rest/v1/grocery_lists") == 0)

        itemsFail = false
        device.server.clearLog()
        await device.engine.reconcileUnit(root.id)
        await device.engine.settle()
        let order = device.server.writes.map(\.path).filter { $0 == "/rest/v1/list_items" || $0 == "/rest/v1/grocery_lists" }
        #expect(Array(order.prefix(2)) == ["/rest/v1/list_items", "/rest/v1/grocery_lists"])
        let sent = device.server.writes.filter { $0.path == "/rest/v1/list_items" }.map { "\($0.body)" }.joined()
        #expect(!sent.isEmpty && !sent.contains("made-up door code"))
    }

    // MARK: Security review 2, the leftover gap: items deleted while a list was private

    /// The server as a backup left it: a live row for each of `list`'s items, one for an item deleted on this phone
    /// since, and one somebody else wrote. `clearlist_backup_prune` deletes as the RPC does.
    private func backedUp(_ list: ClearList, keeping names: [String]) -> [ListItem] {
        let server = device.server
        if server.row(list.id) == nil { server.put(list.id, name: list.name, parent: nil, root: nil, layout: list.layout) }
        let kept = names.map { device.plan($0, in: list) }
        let rows = kept.map { ($0.id, $0.name, device.scope) }
            + [(UUID(), "Deleted secret", device.scope), (UUID(), "Theirs", "someone-else")]
        for (id, name, author) in rows {
            server.putItem(id, name: name, in: list.id, by: author)
            var stored = server.items[lower(list.id)] ?? []
            stored[stored.count - 1]["user_id"] = author
            server.items[lower(list.id)] = stored
        }
        return kept
    }

    private func prunes() {
        let server = device.server
        server.intercept = { request in
            guard request.url?.path == "/rest/v1/rpc/clearlist_backup_prune",
                  let body = request.httpBody.flatMap({ try? JSONSerialization.jsonObject(with: $0) }) as? [String: Any]
            else { return nil }
            for entry in body["p_lists"] as? [[String: Any]] ?? [] {
                let list = entry["list_id"] as? String ?? ""
                let keep = Set(entry["item_ids"] as? [String] ?? [])
                server.items[list]?.removeAll { !keep.contains(($0["id"] as? String ?? "").lowercased()) }
            }
            return (Data("{}".utf8), HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }
    }

    private func serverNames(_ list: ClearList) -> [String] {
        (device.server.items[lower(list.id)] ?? []).compactMap { $0["name"] as? String }.sorted()
    }

    /// The prune is sent, and before `write` (the request that makes the list readable, or comes before it).
    private func prunedBefore(_ write: String) -> Bool {
        let paths = device.server.writes.map(\.path)
        guard let prune = paths.firstIndex(of: "/rest/v1/rpc/clearlist_backup_prune"),
              let next = paths.firstIndex(of: write) else { return false }
        return prune < next
    }

    private func personal(_ name: String, layout: String? = nil) -> ClearList {
        let list = ClearList(name: name, emoji: "🛒")
        list.layout = layout
        list.backupAccountScope = device.scope
        device.context.insert(list)
        return list
    }

    @Test func sharingAListDeletesTheRowsOfItemsDeletedWhilePrivate() async throws {
        let list = personal("Shopping")
        _ = backedUp(list, keeping: ["Milk"])
        try await device.start()
        prunes()
        _ = try await device.engine.shareList(list)
        await device.engine.settle()
        #expect(serverNames(list) == ["Milk", "Theirs"])
        #expect(prunedBefore("/rest/v1/grocery_lists"))
        // Nor does it come back here.
        await device.engine.reconcileUnit(list.id)
        await device.engine.settle()
        #expect(list.items.map(\.name).contains("Deleted secret") == false)
    }

    @Test func aShareWhoseTidyUpFailsSharesNothingAndARetryDoes() async throws {
        let list = personal("Shopping")
        _ = backedUp(list, keeping: [])   // every item deleted: nothing to send, the rows still go
        try await device.start()
        device.server.intercept = { request in
            guard request.url?.path == "/rest/v1/rpc/clearlist_backup_prune" else { return nil }
            throw URLError(.networkConnectionLost)
        }
        await #expect(throws: (any Error).self) { try await device.engine.shareList(list) }
        #expect(device.server.count("POST /rest/v1/grocery_lists") == 0)
        #expect(device.server.count("POST /rest/v1/list_shares") == 0)
        #expect(device.server.count("POST /rest/v1/share_invites") == 0)
        prunes()
        _ = try await device.engine.shareList(list)
        #expect(serverNames(list) == ["Theirs"])
    }

    @Test func sharingATripDeletesThem() async throws {
        let root = device.trip(role: nil)
        root.backupAccountScope = device.scope
        _ = backedUp(root, keeping: ["Hotel"])
        try await device.start()
        prunes()
        _ = try await device.engine.shareList(root)
        await device.engine.settle()
        #expect(serverNames(root) == ["Hotel", "Theirs"])
        #expect(prunedBefore("/rest/v1/grocery_lists"))
    }

    @Test func sharingAGroupDeletesThemFromItsLists() async throws {
        let group = personal("Home", layout: GroupLayout.group)
        let list = personal("Shopping")
        list.groupID = group.id
        device.server.put(group.id, name: "Home", parent: nil, root: nil, layout: GroupLayout.group)
        _ = backedUp(list, keeping: ["Milk"])
        try await device.start()
        prunes()
        _ = try await device.engine.shareList(group)
        await device.engine.settle()
        #expect(serverNames(list) == ["Milk", "Theirs"])
        #expect(prunedBefore("/rest/v1/grocery_lists"))
    }

    @Test func movingAListIntoASharedGroupDeletesThemBeforeItJoins() async throws {
        let group = personal("Home", layout: GroupLayout.group)
        group.isSharedRemotely = true
        group.sharedAccountScope = device.scope
        group.shareRole = "owner"
        group.shareOwnerId = device.scope
        let list = personal("Shopping")
        _ = backedUp(list, keeping: ["Milk"])
        try await device.start()
        prunes()
        try? await device.engine.moveList(list, into: group)
        #expect(serverNames(list) == ["Milk", "Theirs"])
        #expect(prunedBefore("/rest/v1/rpc/clearlist_group_add_list"))
    }

    /// The network drops after the rows are deleted and before the list's row moves: nothing has moved, and the
    /// retry moves it with the rows still gone.
    @Test func movingIntoASharedTripDeletesThemAndSurvivesAFailureHalfWay() async throws {
        let root = device.trip()
        let madrid = device.stop("Madrid", under: root)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        _ = backedUp(madrid, keeping: ["Hotel"])
        try await device.start()
        prunes()
        let prune = device.server.intercept
        var drops = true
        device.server.intercept = { request in
            if drops, request.httpMethod == "POST", request.url?.path == "/rest/v1/list_items" {
                throw URLError(.networkConnectionLost)
            }
            return try await prune?(request)
        }
        device.engine.treeListAdded(madrid)
        await device.engine.settle()
        #expect(serverNames(madrid) == ["Hotel", "Theirs"])
        #expect(device.server.count("POST /rest/v1/grocery_lists") == 0)

        drops = false
        await device.engine.reconcileUnit(root.id)
        await device.engine.settle()
        #expect(device.server.count("POST /rest/v1/grocery_lists") == 1)
        #expect(serverNames(madrid) == ["Hotel", "Theirs"])
    }

    /// The other phone's side: an item it holds whose row the share deleted (iCloud hadn't brought it to the sharing
    /// phone) is sent by its first pull as a normal item, once.
    @Test func anItemOnlyThisPhoneHoldsIsSentAgainOnceTheListIsShared() async throws {
        let list = personal("Shopping")
        list.isSharedRemotely = true
        list.sharedAccountScope = device.scope
        list.shareRole = "owner"
        list.shareOwnerId = device.scope
        device.server.put(list.id, name: "Shopping", parent: nil, root: nil, layout: nil)
        let late = device.plan("Added on the iPad", in: list)
        try await device.start()
        for _ in 0..<2 {
            await device.engine.reconcileUnit(list.id)
            await device.engine.settle()
        }
        #expect(serverNames(list) == ["Added on the iPad"])
        #expect(device.server.count("POST /rest/v1/list_items") == 1)
        #expect(list.items.contains { $0.id == late.id })
    }

    // MARK: S1: the pull's generation (`since: started`)

    /// The upload's reply confirms a stop after a tree pull's fetch began; the pull's older snapshot lacks it.
    /// Without `since: started` the confirmed stop reads as one the server dropped, and is detached.
    @Test func aPullOlderThanAnUploadKeepsTheStopItConfirmed() async throws {
        let root = device.trip()
        let rome = device.stop("Rome", under: root)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        try await device.start()
        let romeID = rome.id

        device.server.holdsNextTreeFetch = true
        let pull = Task { await device.engine.reconcileUnit(root.id) }
        await device.untilTreeIsHeld()
        device.engine.treeListAdded(rome)            // uploads now: the reply confirms it
        await device.engine.settle()
        #expect(device.engine.hasServerBaseline(romeID) && device.server.isLive(romeID))
        device.server.releaseTree()
        await pull.value
        await device.engine.settle()

        let kept = try #require(device.list(romeID))
        #expect(kept.parentListID == root.id && kept.rootListID == root.id && kept.isSharedRemotely && kept.isArchived)
        #expect(device.lists(named: "Rome").count == 1)
    }

    // MARK: S1: catching up after a rebind (`onJoined`), and `needsRebind`

    /// A stop arriving live changes the channel's bindings: it joins again and owes one tree pull once the new join
    /// is acknowledged (a plan added meanwhile is only in a pull). A row that leaves the bindings as they are
    /// rejoins nothing and owes nothing.
    @Test func aTripsChannelRejoinsAndCatchesUpOnlyWhenItsBindingsChange() async throws {
        let owner = "00000000-0000-0000-0000-0000000000a1"
        let root = device.trip(role: "editor", owner: owner)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil, owner: owner)
        device.server.members[lower(root.id)] = [["id": "m1", "list_id": lower(root.id), "user_id": device.scope, "role": "editor"]]
        try await device.start()
        device.engine.subscribe(to: root)
        await device.engine.settle()
        device.channel(root.id).onJoined?()              // the first join: nothing owed
        await device.engine.settle()
        #expect(device.engine.boundBindings(root.id)?.first?.filter == "list_id=in.(\(lower(root.id)))")
        device.server.clearLog()

        // The owner adds Naples: its row arrives live, and the channel joins again with it bound.
        let naples = UUID()
        device.server.put(naples, name: "Naples", parent: root.id, root: root.id, owner: owner)
        device.receiveList(naples, on: root.id)
        await device.engine.settle()
        let both = [lower(root.id), lower(naples)].sorted().joined(separator: ",")
        #expect(device.engine.boundBindings(root.id)?.first?.filter == "list_id=in.(\(both))")
        #expect(device.server.treeFetches == 0)

        // A plan added during the switch reaches this device only through the pull the acknowledged join owes.
        let pizza = UUID()
        device.server.putItem(pizza, name: "Pizza", in: naples)
        device.channel(root.id).onJoined?()
        await device.engine.settle()
        #expect(device.server.treeFetches == 1)
        #expect(device.list(naples)?.items.map(\.id) == [pizza])
        device.channel(root.id).onJoined?()              // owed once
        await device.engine.settle()
        #expect(device.server.treeFetches == 1)

        // A rename keeps the bindings: no new join, so nothing is owed.
        device.server.put(naples, name: "Napoli", parent: root.id, root: root.id, owner: owner)
        device.receiveList(naples, on: root.id, kind: .update)
        await device.engine.settle()
        #expect(device.list(naples)?.name == "Napoli")
        device.channel(root.id).onJoined?()
        await device.engine.settle()
        #expect(device.server.treeFetches == 1)
    }

    // MARK: S1: a live create pulls the new stop's items

    /// A stop's row created live: its plans' events were filtered out until the channel rebinds, so its items are
    /// pulled at once.
    @Test func aStopCreatedLiveArrivesWithItsPlans() async throws {
        let owner = "00000000-0000-0000-0000-0000000000a1"
        let root = device.trip(role: "editor", owner: owner)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil, owner: owner)
        device.server.members[lower(root.id)] = [["id": "m1", "list_id": lower(root.id), "user_id": device.scope, "role": "editor"]]
        try await device.start()
        device.engine.subscribe(to: root)
        await device.engine.settle()
        device.server.clearLog()

        let naples = UUID(), pizza = UUID()
        device.server.put(naples, name: "Naples", parent: root.id, root: root.id, owner: owner)
        device.server.putItem(pizza, name: "Pizza", in: naples)
        device.receiveList(naples, on: root.id)
        await device.engine.settle()

        let adopted = try #require(device.list(naples))
        #expect(adopted.parentListID == root.id && adopted.shareRole == "editor" && adopted.isArchived)
        #expect(adopted.items.map(\.id) == [pizza])
        #expect(device.server.treeFetches == 0)
    }

    // MARK: S1: the upload checks' dispatch

    /// Another device uploaded the stop after this pull's snapshot: the upload reads its row, finds it live under
    /// this trip and takes the server's copy instead of sending its own.
    @Test func aStopAnotherDeviceUploadedFirstIsAdoptedNotSent() async throws {
        let root = device.trip()
        let rome = device.stop("Rome", under: root)       // iCloud brought it: a seeded baseline, not intended
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        try await device.start()
        let romeID = rome.id

        device.server.holdsNextTreeFetch = true
        let pull = Task { await device.engine.reconcileUnit(root.id) }
        await device.untilTreeIsHeld()
        device.server.put(romeID, name: "Roma", parent: root.id, root: root.id)   // the other device's upload
        device.server.releaseTree()
        await pull.value
        await device.engine.settle()

        let adopted = try #require(device.list(romeID))
        #expect(adopted.name == "Roma" && device.engine.hasServerBaseline(romeID))
        #expect(device.server.count("POST /rest/v1/grocery_lists") == 0)
        #expect(device.engine.treeUploadIntents.isEmpty)
    }

    /// A stop added here whose row is a tombstone under this trip (deleted on another device): deletion wins.
    @Test func aStopTombstonedUnderItsTripIsRemovedNotUploaded() async throws {
        let root = device.trip()
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        try await device.start()
        let rome = device.stop("Rome", under: root)
        _ = device.plan("Colosseum", in: rome)
        try device.context.save()
        device.server.put(rome.id, name: "Rome", parent: root.id, root: root.id, deleted: true)
        let romeID = rome.id

        device.engine.treeListAdded(rome)
        await device.engine.settle()

        #expect(device.list(romeID) == nil)
        #expect(device.server.count("POST /rest/v1/grocery_lists") == 0)
        #expect(device.engine.treeUploadIntents.isEmpty)
    }

    /// A list this device moved in whose id is a tombstone in another trip goes up under new ids (the same on every
    /// device), and its sub-stop follows it.
    @Test func aListMovedInOverATombstoneElsewhereGoesUpUnderNewIDs() async throws {
        let root = device.trip()
        let other = UUID()
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        try await device.start()
        let rome = device.stop("Rome", under: root)
        let sub = device.stop("Trastevere", under: rome, root: root)
        let colosseum = device.plan("Colosseum", in: rome)
        try device.context.save()
        let old = rome.id, oldPlan = colosseum.id
        device.server.put(old, name: "Rome", parent: other, root: other, deleted: true)
        device.server.offline = true                      // added offline: intended, sent by the next pull
        device.engine.treeListAdded(rome)
        device.engine.treeListAdded(sub)
        await device.engine.settle()
        device.server.offline = false
        await device.manager.loadMyDisplayName()
        device.server.failsItemPulls = true               // what the upload kept is all there is

        await device.engine.reconcileUnit(root.id)
        await device.engine.settle()

        let renamed = TripTreeSync.readoptedID(old)
        #expect(rome.id == renamed && sub.parentListID == renamed)
        #expect(device.server.isLive(renamed) && device.server.string(device.server.row(renamed), "root_list_id") == lower(root.id))
        #expect(device.server.string(device.server.row(sub.id), "parent_list_id") == lower(renamed))
        #expect(!device.server.isLive(old))
        #expect(device.engine.treeUploadIntents.isEmpty)
        // Its plans go up with the adder's name, kept here too, before any pull brings it back (S5).
        #expect(colosseum.id == TripTreeSync.readoptedID(oldPlan) && colosseum.addedBy == "Sam")
        #expect(device.server.items[lower(renamed)]?.last?["added_by"] as? String == "Sam")
    }

    /// The tree guard refuses a stop (a race with another owner device): it becomes a personal top-level list,
    /// never retried.
    @Test func aRefusedStopUploadIsDetachedNotRetried() async throws {
        let root = device.trip()
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        try await device.start()
        let rome = device.stop("Rome", under: root)
        try device.context.save()
        let old = rome.id
        device.server.refused = [lower(old)]

        device.engine.treeListAdded(rome)
        await device.engine.settle()

        let detached = try #require(device.lists(named: "Rome").first)
        #expect(detached.id != old && detached.parentListID == nil && detached.rootListID == nil)
        #expect(!detached.isSharedRemotely && detached.shareRole == nil && !detached.isArchived)
        #expect(device.engine.treeUploadIntents.isEmpty)
    }

    // MARK: S1: re-adoption in the tree pull

    /// A stop another owner device made while the trip was personal, brought by iCloud after this device shared it
    /// (and its row tombstoned by the share's clean-up): the pull re-adopts it under new ids and uploads it.
    @Test func aStopICloudBroughtAfterTheShareIsReadoptedAndUploaded() async throws {
        let root = device.trip()
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        let late = device.stop("Naples", under: root)
        late.isSharedRemotely = false
        late.sharedAccountScope = nil
        late.shareRole = nil
        late.shareOwnerId = nil
        let old = late.id
        device.server.put(old, name: "Naples", parent: root.id, root: root.id, deleted: true)
        try await device.start()

        await device.engine.reconcileUnit(root.id)
        await device.engine.settle()

        let renamed = TripTreeSync.readoptedID(old)
        let adopted = try #require(device.list(renamed))
        #expect(adopted.isSharedRemotely && adopted.shareRole == "owner" && adopted.isArchived)
        #expect(device.server.isLive(renamed) && device.server.string(device.server.row(renamed), "root_list_id") == lower(root.id))
        #expect(device.engine.hasServerBaseline(renamed))
    }

    // MARK: S1: sharing a trip's clean-up

    /// Rows under the trip from its personal backups that its tree here lacks: a list moved out keeps its own
    /// shape (its row, cut to the bounds where it's kept, reshaped); a list moved into another of the owner's
    /// shared trips goes up there now; a list no device has is tombstoned.
    @Test func sharingATripCleansUpRowsItsTreeNoLongerHas() async throws {
        let root = device.trip(role: nil)
        let kept = device.stop("Kept", under: root)
        let movedOut = ClearList(name: String(repeating: "é", count: ServerBounds.nameLength + 20), emoji: "🧭")
        movedOut.backupAccountScope = device.scope
        device.context.insert(movedOut)
        let spain = device.trip("Spain")
        let seville = device.stop("Seville", under: spain)
        let deleted = UUID()
        device.server.put(spain.id, name: "Spain", parent: nil, root: nil)
        for (id, name) in [(root.id, "Italy"), (kept.id, "Kept"), (movedOut.id, "Moved out"), (seville.id, "Seville"),
                           (deleted, "Deleted")] {
            device.server.put(id, name: name, parent: id == root.id ? nil : root.id, root: id == root.id ? nil : root.id)
        }
        try await device.start()

        _ = try await device.engine.shareList(root)
        await device.engine.settle()

        let reshaped = try #require(device.server.row(movedOut.id))
        #expect(reshaped["parent_list_id"] is NSNull && reshaped["root_list_id"] is NSNull && !(reshaped["deleted_at"] is String))
        #expect(movedOut.name.unicodeScalars.count == ServerBounds.nameLength && reshaped["name"] as? String == movedOut.name)
        #expect(device.server.string(device.server.row(seville.id), "root_list_id") == lower(spain.id))
        #expect(device.server.isLive(seville.id) && seville.parentListID == spain.id)
        #expect(!device.server.isLive(deleted))
        #expect(device.server.isLive(kept.id) && kept.isSharedRemotely)
    }

    // MARK: S2: a member's stop that iCloud brought during a pull

    /// A member's other iPhone adopted Naples and iCloud brought it here after this pull's fetch began: the older
    /// snapshot lacks it, but it was never asked about, so the pull keeps it (a delete would be mirrored back).
    @Test func aMemberKeepsAStopICloudBroughtDuringAPull() async throws {
        let owner = "00000000-0000-0000-0000-0000000000a1"
        let root = device.trip(role: "editor", owner: owner)
        let gone = device.stop("Gone", under: root)       // known when the fetch began, and absent: removed
        device.server.put(root.id, name: "Italy", parent: nil, root: nil, owner: owner)
        try await device.start()
        let goneID = gone.id

        device.server.holdsNextTreeFetch = true
        let pull = Task { await device.engine.reconcileUnit(root.id) }
        await device.untilTreeIsHeld()
        let naples = UUID()
        device.server.put(naples, name: "Naples", parent: root.id, root: root.id, owner: owner)
        let brought = device.stop("Naples", under: root)
        brought.id = naples
        try device.context.save()
        device.server.releaseTree()
        await pull.value
        await device.engine.settle()

        #expect(device.list(naples)?.parentListID == root.id)
        #expect(device.list(goneID) == nil)
    }

    // MARK: S4: an own-account stop row

    /// The owner added Naples on their Android phone: its row comes back with this account's id, which iCloud
    /// won't bring. The tree is pulled and the stop adopted; a burst of such rows pulls at most twice.
    @Test func anOwnAccountStopRowPullsTheTree() async throws {
        let root = device.trip()
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        try await device.start()
        device.engine.subscribe(to: root)
        await device.engine.settle()
        device.server.clearLog()

        let naples = UUID()
        device.server.put(naples, name: "Naples", parent: root.id, root: root.id, by: device.scope)
        device.receiveList(naples, on: root.id)
        device.receiveList(naples, on: root.id, kind: .update)
        device.receiveList(naples, on: root.id, kind: .update)
        await device.engine.settle()

        let adopted = try #require(device.list(naples))
        #expect(adopted.parentListID == root.id && adopted.isSharedRemotely && adopted.shareRole == "owner")
        #expect((1...2).contains(device.server.treeFetches))
    }
}

// MARK: - Harness additions (TB2): item PATCHes as PostgREST answers them, plain shared lists, member rows

extension TreeServer {
    /// `list_items` PATCHes answered as PostgREST does: `id=eq.` picks the row (with `deleted_at=is.null`, only a live
    /// one), its columns take the body's, and its id comes back (`select=id`); no such row, an empty reply. (The
    /// server's own answer to every PATCH is empty, so without this the engine follows each with a full-row upsert.)
    /// The reply carries the stored `is_checked`, as the real one does for a tick.
    func answersItemPatches() {
        intercept = { [unowned self] request in
            guard request.httpMethod == "PATCH", request.url?.path == "/rest/v1/list_items" else { return nil }
            let params = Dictionary((request.url?.query ?? "").split(separator: "&").map { part -> (String, String) in
                let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
                return (pair[0], pair.count > 1 ? pair[1] : "")
            }, uniquingKeysWith: { first, _ in first })
            let fields = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any] ?? [:]
            guard let id = params["id"].map({ String($0.dropFirst(3)).lowercased() }) else { return self.reply(200, [[String: Any]]()) }
            for (list, rows) in self.items {
                guard let index = rows.firstIndex(where: { ($0["id"] as? String)?.lowercased() == id }) else { continue }
                if params["deleted_at"] == "is.null", rows[index]["deleted_at"] is String { break }
                for (key, value) in fields { self.items[list]?[index][key] = value }
                self.items[list]?[index]["last_modified_by"] = self.userID
                // The tick state it stored comes back too: a patch that carries `is_checked` reads it, and a reply
                // without it reads as a tick the rules refused.
                var stored: [String: Any] = ["id": id, "is_checked": self.items[list]?[index]["is_checked"] as? Bool ?? false]
                if let by = self.items[list]?[index]["checked_by_id"] as? String { stored["checked_by_id"] = by }
                return self.reply(200, [stored])
            }
            return self.reply(200, [[String: Any]]())
        }
    }

    /// The bodies of the `list_items` PATCHes sent, in order.
    var itemPatches: [[String: Any]] {
        writes.filter { $0.method == "PATCH" && $0.path == "/rest/v1/list_items" }.compactMap { $0.body as? [String: Any] }
    }
}

extension TreeDevice {
    /// A plain (not a trip) shared list of this account in the store, as its server row reads (`TreeServer.put`).
    func sharedList(_ name: String, role: String = "owner", owner: String? = nil) -> ClearList {
        let list = ClearList(name: name, emoji: "🧭", accentColorHex: "#2DD4BF")
        list.backupAccountScope = scope
        list.isSharedRemotely = true
        list.sharedAccountScope = scope
        list.shareRole = role
        list.shareOwnerId = owner ?? scope
        context.insert(list)
        return list
    }

    /// A `list_shares` row of `list`.
    func membership(_ id: String, user: String, role: String, name: String? = nil, of list: UUID) -> [String: Any] {
        var row: [String: Any] = ["id": id, "list_id": lower(list), "user_id": user, "role": role]
        if let name { row["display_name"] = name }
        return row
    }

    /// A row of `table` on `listID`'s channel, as Realtime sends it.
    func receive(_ table: String, _ kind: RealtimePostgresChange.Kind = .insert, record: [String: Any] = [:],
                 old: [String: Any] = [:], on listID: UUID) {
        channel(listID).onPostgresChange?(RealtimePostgresChange(kind: kind, table: table, record: record, oldRecord: old))
    }
}

// MARK: - The channel's other rows (IOS-T13): the feed, memberships, the list's own echo

extension TripTreeEngineTests {
    private static let ownerID = "00000000-0000-0000-0000-0000000000a1"
    private static let samID = "00000000-0000-4000-8000-00000000005a"

    private func memberReads() -> Int { device.server.count("GET /rest/v1/list_shares?list_id=") }

    /// Every `list_activity` row on the channel goes on top of the list's feed, which keeps the newest 50; a row the
    /// feed can't show (an action it doesn't know, a row that doesn't decode) is left out. Nothing is fetched again.
    @Test func activityEventPrependsAndCapsAtFifty() async throws {
        let list = device.sharedList("Groceries", role: "editor", owner: Self.ownerID)
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: Self.ownerID, layout: nil)
        device.server.members[lower(list.id)] = [device.membership("m-me", user: device.scope, role: "editor", of: list.id)]
        try await device.start()
        device.engine.subscribe(to: list)
        await device.engine.settle()
        #expect(device.engine.activityByList[list.id]?.isEmpty == true)   // the subscribe's read: nothing yet
        device.server.clearLog()

        func row(_ n: Int, action: String = "added") -> [String: Any] {
            ["id": "a-\(n)", "list_id": lower(list.id), "user_id": Self.samID, "user_name": "Sam", "action": action,
             "item_name": "Item \(n)", "item_emoji": "🍎", "created_at": String(format: "2026-11-12T10:%02d:%02d+00:00", n / 60, n % 60)]
        }
        for n in 1...55 { device.receive("list_activity", record: row(n), on: list.id) }
        device.receive("list_activity", record: row(56, action: "renamed"), on: list.id)
        var undated = row(57)
        undated.removeValue(forKey: "created_at")
        device.receive("list_activity", record: undated, on: list.id)
        await device.engine.settle()

        let feed = try #require(device.engine.activityByList[list.id])
        #expect(feed.count == 50)
        #expect(feed.map(\.description) == (6...55).reversed().map { "added 🍎 Item \($0)" })
        #expect(feed.allSatisfy { $0.collaboratorName == "Sam" })
        #expect(feed.first?.timestamp == SupabaseTimestamp.parse("2026-11-12T10:00:55+00:00"))
        #expect(device.server.log.isEmpty)
    }

    /// A `list_shares` DELETE carries only the row's id (RLS) and reaches every list's channel: it's this list's only
    /// when the id is one of its members' (in any case), and then the members are read again; an INSERT is read
    /// whatever its row. This device's own row gone makes the copy a revoked one.
    @Test func shareDeleteForAnotherListIsIgnored() async throws {
        let list = device.sharedList("Groceries", role: "editor", owner: Self.ownerID)
        let key = lower(list.id)
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: Self.ownerID, layout: nil)
        let me = device.membership("m-me", user: device.scope, role: "editor", of: list.id)
        let owner = device.membership("m-owner", user: Self.ownerID, role: "owner", name: "Olive", of: list.id)
        let sam = device.membership("m-sam", user: Self.samID, role: "editor", name: "Sam", of: list.id)
        device.server.members[key] = [me, owner, sam]
        try await device.start()
        device.engine.subscribe(to: list)
        await device.engine.settle()
        #expect(device.engine.members(of: list.id).map(\.id) == ["m-me", "m-owner", "m-sam"])
        device.server.clearLog()

        device.receive("list_shares", .delete, old: ["id": "m-elsewhere"], on: list.id)
        device.receive("list_shares", .delete, old: [:], on: list.id)
        await device.engine.settle()
        #expect(memberReads() == 0)

        device.server.members[key] = [me, owner]
        device.receive("list_shares", .delete, old: ["id": "M-SAM"], on: list.id)
        await device.engine.settle()
        #expect(memberReads() == 1 && device.engine.members(of: list.id).map(\.id) == ["m-me", "m-owner"])

        let dee = device.membership("m-dee", user: UUID().uuidString.lowercased(), role: "viewer", name: "Dee", of: list.id)
        device.server.members[key] = [me, owner, dee]
        device.receive("list_shares", record: dee, on: list.id)
        await device.engine.settle()
        #expect(memberReads() == 2 && device.engine.members(of: list.id).map(\.id) == ["m-me", "m-owner", "m-dee"])

        device.server.members[key] = [owner, dee]
        device.receive("list_shares", .delete, old: ["id": "m-me"], on: list.id)
        await device.engine.settle()
        #expect(memberReads() == 3 && list.shareRole == "revoked" && list.isArchived)
        #expect(device.engine.members(of: list.id).isEmpty)
    }

    /// The list's own row arriving with this account as its last writer is this device's echo (here a late one of an
    /// earlier name): it isn't applied, so it can't undo what was done since. Another member's row is.
    @Test func ownRootEchoIsSuppressed() async throws {
        let list = device.sharedList("Weekly shop")
        device.server.put(list.id, name: "Weekly shop", parent: nil, root: nil, layout: nil)
        try await device.start()
        device.engine.subscribe(to: list)
        await device.engine.settle()
        device.server.clearLog()

        device.server.put(list.id, name: "Weekly", parent: nil, root: nil, by: device.scope, layout: nil)
        device.receiveList(list.id, on: list.id, kind: .update)
        await device.engine.settle()
        #expect(list.name == "Weekly shop")

        device.server.put(list.id, name: "Xmas shop", parent: nil, root: nil, by: Self.samID, layout: nil)
        device.receiveList(list.id, on: list.id, kind: .update)
        await device.engine.settle()
        #expect(list.name == "Xmas shop")
        #expect(device.server.log.isEmpty)
    }
}
