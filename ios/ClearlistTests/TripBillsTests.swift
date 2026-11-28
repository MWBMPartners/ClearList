//
//  TripBillsTests.swift
//  ClearlistTests
//
//  Trips × bills (the cross-milestone seams review, S1-S5): what a trip screen's bill entry points cover (its
//  node and everything below it), the bills list's sections, the pick banner across a node's lists, a bill alert
//  routed to the screen of the stop it's on, a stop's alert opening its trip, Make This a Trip keeping a list's
//  bills, a stop's bills naming its trip's people (S1); muting a trip through its root (S2); a stop with bills
//  staying in its trip, and a backup that can't move a stop still backing up the rest (S3); a list leaving the
//  device's synced set forgetting its bills (S4); personal bills following a list that takes new ids (S5).
//  A real engine over scripted servers (`TreeServer`, `BillServer`), in-memory stores, no network. Android ports
//  these under the same names.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
private let unit = BillMath.partsPerUnit
/// The owner of the trips a member device is on.
private let tripOwner = "00000000-0000-4000-8000-0000000000a1"
/// Sam, another member.
private let samID = "00000000-0000-4000-8000-00000000005a"

private func billContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: Bill.self, BillLine.self, BillParticipant.self, BillClaim.self, BillSettlement.self,
                                       ClearList.self, ListItem.self, configurations: config)
    return (container, ModelContext(container))
}

@MainActor private func personalTrip(_ name: String = "Italy", in context: ModelContext) -> ClearList {
    let list = ClearList(name: name, emoji: "🧭", accentColorHex: "#2DD4BF")
    list.layout = TripLayout.itinerary
    list.backupAccountScope = "acct"
    context.insert(list)
    return list
}

@MainActor private func personalStop(_ name: String, under parent: ClearList, order: Int = 0, in context: ModelContext) -> ClearList {
    let list = ClearList(name: name, emoji: "🧭")
    list.layout = TripLayout.itinerary
    list.parentListID = parent.id
    list.rootListID = parent.treeRootID
    list.sortOrderInParent = order
    list.fileUnderTrip()
    TripTreeEdits.inheritSharing(list, from: parent)
    context.insert(list)
    return list
}

/// A personal bill on `listID`: Pasta 12.00, You and Jo (a guest), You paid.
@MainActor @discardableResult
private func personalBill(_ merchant: String, on listID: UUID?, in context: ModelContext,
                          at date: Date = Date(timeIntervalSince1970: 1_794_480_000)) throws -> BillSnapshot {
    var draft = BillDraft(currency: "GBP")
    draft.merchant = merchant
    draft.lines = [BillDraft.Line(name: "Pasta", quantity: 1, totalMinor: 1200)]
    return try LocalBillStore(context: context, now: { date }).create(draft: draft, listID: listID, people: [.me, .guest(name: "Jo")],
                                                                      payer: .me, mode: .onePaid)
}

/// One signed-in device whose engine syncs trips (`TreeServer`) and their bills (`BillServer`, through
/// `SharedBills`): the bill tables and list-notify go to the bill server, everything else to the tree server.
@MainActor
final class TripBillsDevice {
    let bills: BillDevice
    let tree: TreeServer
    let engine: SharedListSyncEngine
    let container: ModelContainer
    let context: ModelContext
    /// Holds each bill pull's `bills` GET until it's cleared (a pull under way).
    var holdsBillPulls = false
    private(set) var isHoldingBillPull = false

    init() throws {
        let bills = BillDevice()
        self.bills = bills
        tree = TreeServer(userID: bills.me)
        engine = SharedListSyncEngine(supabase: bills.manager, realtime: RealtimeClient(), connectsRealtime: false, bills: bills.bills)
        container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        context = ModelContext(container)
        bills.server.intercept = { [weak self] request in
            guard let self else { return nil }
            let path = request.url?.path ?? ""
            let table = path.replacingOccurrences(of: "/rest/v1/", with: "")
            guard BillTables.names.contains(table) || path == "/functions/v1/list-notify" else { return try await self.tree.handle(request) }
            if self.holdsBillPulls, request.httpMethod == "GET", table == "bills", request.url?.query?.hasPrefix("list_id=") == true {
                self.isHoldingBillPull = true
                while self.holdsBillPulls { try? await Task.sleep(for: .milliseconds(2)) }
                self.isHoldingBillPull = false
            }
            return nil
        }
    }

    var me: String { bills.me }
    var store: SharedBills { bills.bills }

    /// Bills are available; the engine is configured with what's in the store, offline (nothing is pulled).
    func start() async throws {
        try context.save()
        await bills.start()
        bills.server.offline = true
        engine.configure(context: context)
        await engine.settle()
        await store.settle()
        bills.server.offline = false
        tree.clearLog()
        bills.server.clearLog()
    }

    func remove() {
        bills.remove()
        TreeDevice.removeDefaults(scope: me)
    }

    func trip(role: String, owner: String? = nil) -> ClearList {
        let list = ClearList(name: "Italy", emoji: "🧭", accentColorHex: "#2DD4BF")
        list.layout = TripLayout.itinerary
        list.backupAccountScope = me
        list.isSharedRemotely = true
        list.sharedAccountScope = me
        list.shareRole = role
        list.shareOwnerId = owner ?? me
        context.insert(list)
        return list
    }

    func stop(_ name: String, under parent: ClearList, order: Int = 0) -> ClearList {
        let list = ClearList(name: name, emoji: "🧭")
        list.layout = TripLayout.itinerary
        list.parentListID = parent.id
        list.rootListID = parent.treeRootID
        list.sortOrderInParent = order
        list.fileUnderTrip()
        TripTreeEdits.inheritSharing(list, from: parent)
        context.insert(list)
        return list
    }

    func list(_ id: UUID) -> ClearList? {
        (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate<ClearList> { $0.id == id })))?.first
    }

    func cacheFile(_ listID: UUID) -> URL { bills.cacheDirectory.appendingPathComponent("\(lower(listID)).json") }

    /// A claim of mine on the bill's first line, left in the outbox (writes fail).
    func queueClaim(on bill: BillSnapshot) throws {
        bills.server.failsWrites = true
        try store.setClaim(parts: unit, line: bill.lines[0].id, participant: try #require(store.myParticipantID(in: bill)), bill: bill.id)
    }

    func untilBillPullIsHeld() async {
        for _ in 0..<5_000 where !isHoldingBillPull { try? await Task.sleep(nanoseconds: 1_000_000) }
    }
}

@MainActor
@Suite(.serialized) struct TripBillsTests {

    // MARK: S1: a trip screen's bill entry points

    @Test func aTripScreensBillsCoverItsNodeAndEverythingBelowIt() throws {
        let (container, context) = try billContext()
        _ = container
        let root = personalTrip(in: context)
        let rome = personalStop("Rome", under: root, order: 0, in: context)
        let naples = personalStop("Naples", under: root, order: 1, in: context)
        let trastevere = personalStop("Trastevere", under: rome, in: context)
        let lists = [root, trastevere, naples, rome]
        // The trip's root covers the whole trip, a stop its own sub-stops, a leaf only itself.
        #expect(TripBills.scope(of: root, in: lists).map(\.id) == [root.id, rome.id, naples.id, trastevere.id])
        #expect(TripBills.scope(of: rome, in: lists).map(\.id) == [rome.id, trastevere.id])
        #expect(TripBills.scope(of: naples, in: lists).map(\.id) == [naples.id])
    }

    @Test func scanBillShowsToWhoeverEditsTheTrip() {
        let personal = ClearList(name: "Italy")
        personal.layout = TripLayout.itinerary
        let mine = TripAccess(isShared: false, role: nil)
        #expect(TripBills.showsScan(node: personal, access: mine, readOnly: false, sharedCanCreate: false), "A personal trip always can")
        #expect(!TripBills.showsScan(node: personal, access: mine, readOnly: true, sharedCanCreate: true), "Not the Archive's read-only trip")
        let shared = ClearList(name: "Italy")
        shared.layout = TripLayout.itinerary
        shared.isSharedRemotely = true
        shared.shareRole = "editor"
        let editor = TripAccess(isShared: true, role: "editor")
        #expect(TripBills.showsScan(node: shared, access: editor, readOnly: false, sharedCanCreate: true))
        #expect(!TripBills.showsScan(node: shared, access: editor, readOnly: false, sharedCanCreate: false), "Not until the server has bills")
        shared.shareRole = "viewer"
        #expect(!TripBills.showsScan(node: shared, access: TripAccess(isShared: true, role: "viewer"), readOnly: false, sharedCanCreate: true),
                "Viewers claim; they don't start bills")
    }

    @Test func billsCountsTheNodesBillsAndListsThemStopByStop() throws {
        let (container, context) = try billContext()
        _ = container
        let root = personalTrip(in: context)
        let rome = personalStop("Rome", under: root, order: 0, in: context)
        let naples = personalStop("Naples", under: root, order: 1, in: context)
        let trastevere = personalStop("Trastevere", under: rome, in: context)
        let lists = [root, rome, naples, trastevere]
        let trattoria = try personalBill("Trattoria", on: rome.id, in: context)
        try personalBill("Pizzeria", on: naples.id, in: context)
        try personalBill("Gelato", on: root.id, in: context)
        try personalBill("Elsewhere", on: UUID(), in: context)
        try personalBill("From Receipts", on: nil, in: context)
        let billLists = try context.fetch(FetchDescriptor<Bill>()).map(\.listID)
        let store = LocalBillStore(context: context)
        func count(_ node: ClearList) -> Int {
            TripBills.count(scope: TripBills.scope(of: node, in: lists), isShared: false, sharedBills: { _ in [] }, personalListIDs: billLists)
        }
        #expect(count(root) == 3 && count(rome) == 1 && count(naples) == 1 && count(trastevere) == 0)

        // The trip's bills list: a section per list that has bills, in the trip's order (Trastevere has none).
        let sections = TripBills.sections(scope: TripBills.scope(of: root, in: lists)) { store.bills(listID: $0) }
        #expect(sections.map(\.list.id) == [root.id, rome.id, naples.id])
        #expect(sections.map { $0.bills.map(\.merchant) } == [["Gelato"], ["Trattoria"], ["Pizzeria"]])

        // A shared trip counts the server's bills (a personal bill with a shared list's id stays under Receipts).
        #expect(TripBills.count(scope: [rome, trastevere], isShared: true, sharedBills: { $0 == trastevere.id ? [trattoria] : [] },
                                personalListIDs: billLists) == 1)
    }

    @Test func thePickBannerOffersTheNewestBillAcrossTheNodesLists() throws {
        let (container, context) = try billContext()
        _ = container
        let root = personalTrip(in: context)
        let rome = personalStop("Rome", under: root, order: 0, in: context)
        let naples = personalStop("Naples", under: root, order: 1, in: context)
        let lists = [root, rome, naples]
        let early = Date(timeIntervalSince1970: 1_794_480_000)
        let trattoria = try personalBill("Trattoria", on: rome.id, in: context, at: early)
        let pizzeria = try personalBill("Pizzeria", on: naples.id, in: context, at: early.addingTimeInterval(60))
        let store = LocalBillStore(context: context)
        func pick(_ node: ClearList, dismissed: Set<UUID> = []) -> UUID? {
            TripBills.billToPick(scope: TripBills.scope(of: node, in: lists), bills: { store.bills(listID: $0) }, myUserID: nil,
                                 dismissed: dismissed)?.id
        }
        #expect(pick(root) == pizzeria.id, "The trip's screen offers the newest of the whole trip")
        #expect(pick(rome) == trattoria.id && pick(naples) == pizzeria.id, "A stop's offers its own")
        #expect(pick(root, dismissed: [pizzeria.id]) == trattoria.id)
        // Once I've picked something of it, a bill isn't offered.
        try store.setClaim(parts: unit, line: pizzeria.lines[0].id, participant: try #require(store.myParticipantID(in: pizzeria)),
                           bill: pizzeria.id)
        #expect(pick(root) == trattoria.id && pick(naples) == nil)
    }

    @Test func aBillAlertOpensOnTheScreenOfTheListItIsOn() throws {
        let (container, context) = try billContext()
        _ = container
        let root = personalTrip(in: context)
        let rome = personalStop("Rome", under: root, order: 0, in: context)
        let naples = personalStop("Naples", under: root, order: 1, in: context)
        let trastevere = personalStop("Trastevere", under: rome, in: context)
        let lists = [root, rome, naples, trastevere]
        #expect(TripBills.alertRoute(billListID: rome.id, node: rome, lists: lists) == .open)
        #expect(TripBills.alertRoute(billListID: root.id, node: root, lists: lists) == .open)
        #expect(TripBills.alertRoute(billListID: trastevere.id, node: root, lists: lists) == .push(trastevere.id),
                "The trip's screen goes to the sub-stop, which opens it")
        #expect(TripBills.alertRoute(billListID: root.id, node: naples, lists: lists) == .push(root.id))
        #expect(TripBills.alertRoute(billListID: UUID(), node: root, lists: lists) == .ignore, "Another list's bill")
        #expect(TripBills.alertRoute(billListID: nil, node: root, lists: lists) == .ignore)
    }

    @Test func aStopsAlertOpensItsTrip() throws {
        let (container, context) = try billContext()
        _ = container
        let root = personalTrip(in: context)
        let rome = personalStop("Rome", under: root, in: context)
        let orphan = personalStop("Orphan", under: ClearList(name: "Not here"), in: context)
        try context.save()
        #expect(HomeView.requestedList(lower(rome.id), in: context) === root, "An alert names the stop; its trip opens")
        #expect(HomeView.requestedList(root.id.uuidString, in: context) === root)
        #expect(HomeView.requestedList(orphan.id.uuidString, in: context) == nil, "Its trip isn't on this device")
        root.isArchived = true
        try context.save()
        #expect(HomeView.requestedList(rome.id.uuidString, in: context) == nil, "An archived trip doesn't open")
    }

    @Test func makeThisATripKeepsTheListsBills() throws {
        let (container, context) = try billContext()
        _ = container
        let list = ClearList(name: "Dinner club")
        context.insert(list)
        try personalBill("Dishoom", on: list.id, in: context)
        try context.save()
        #expect(TripTreeEdits.makeTrip(list) && list.isTripNode, "It now opens as a trip")
        let scope = TripBills.scope(of: list, in: [list])
        let billLists = try context.fetch(FetchDescriptor<Bill>()).map(\.listID)
        #expect(TripBills.count(scope: scope, isShared: false, sharedBills: { _ in [] }, personalListIDs: billLists) == 1,
                "The trip's More menu shows Bills (1)")
        let store = LocalBillStore(context: context)
        #expect(TripBills.sections(scope: scope) { store.bills(listID: $0) }.map { $0.bills.map(\.merchant) } == [["Dishoom"]])
    }

    @Test func aStopsBillsNameItsTripsPeople() async throws {
        let device = try TreeDevice()
        defer { TreeDevice.removeDefaults(scope: device.scope) }
        let root = device.trip(role: "editor", owner: tripOwner)
        let rome = device.stop("Rome", under: root)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil, owner: tripOwner)
        device.server.put(rome.id, name: "Rome", parent: root.id, root: root.id, owner: tripOwner)
        device.server.members[lower(root.id)] = [
            ["id": "m1", "list_id": lower(root.id), "user_id": device.scope, "role": "editor"],
            ["id": "m2", "list_id": lower(root.id), "user_id": samID, "role": "editor", "display_name": "Sam"]]
        try await device.start()
        try await device.engine.refreshMembers(listID: rome.id)
        #expect(device.engine.memberListID(of: rome.id) == root.id)
        #expect(device.engine.members(of: rome.id).map(\.userId) == [device.scope, samID])
        #expect(BillNames.forList(rome.id, engine: device.engine).members[samID] == "Sam", "A stop's bill names Sam, not a former member")
    }

    // MARK: S2: a trip is muted on its root

    @Test func mutingATripsStopMutesTheTripOnItsRoot() async throws {
        let device = try TreeDevice()
        defer { TreeDevice.removeDefaults(scope: device.scope) }
        let root = device.trip(role: "editor", owner: tripOwner)
        let rome = device.stop("Rome", under: root)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil, owner: tripOwner)
        device.server.put(rome.id, name: "Rome", parent: root.id, root: root.id, owner: tripOwner)
        device.server.members[lower(root.id)] = [["id": "m1", "list_id": lower(root.id), "user_id": device.scope, "role": "editor",
                                                   "alerts_muted": true]]
        try await device.start()
        #expect(!device.engine.alertsMuted(listID: rome.id))

        try await device.engine.setAlertsMuted(true, listID: rome.id)
        let mute = try #require(device.server.writes.first { $0.path == "/rest/v1/rpc/clearlist_set_list_muted" })
        let body = mute.body as? [String: Any]
        #expect(body?["p_list"] as? String == lower(root.id), "The server reads a trip's mutes on its root")
        #expect(body?["p_muted"] as? Bool == true)
        #expect(device.engine.alertsMuted(listID: rome.id) && device.engine.alertsMuted(listID: root.id), "Read on the root too")
        #expect(device.server.count("GET /rest/v1/list_shares?list_id=eq.\(lower(rome.id))") == 0, "A stop's own members are never read")
    }

    // MARK: S3: a stop with bills stays in its trip

    @Test func aStopWithBillsRefusalKeepsItsHint() async throws {
        let body = Data(#"{"code":"23514","message":"clearlist_tree: a list with bills can't change trips","hint":"has_bills","details":null}"#.utf8)
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh", expiresAt: Date().addingTimeInterval(3600), userId: tripOwner)
        let manager = SupabaseManager(transport: { request in
            (body, HTTPURLResponse(url: request.url!, statusCode: 400, httpVersion: nil, headerFields: nil)!)
        }, session: session)
        do {
            _ = try await manager.patchListMetadataRow(id: lower(UUID()), fields: ["parent_list_id": NSNull()])
            Issue.record("The server refused it")
        } catch let error as SupabaseError {
            #expect(error.isTreeRefusal, "Still a tree refusal: the shape snaps back")
            #expect(error.treeRefusalReason == "has_bills" && error.isStopWithBillsRefusal)
        }
        let deep = SupabaseError.httpError(statusCode: 400, message: SupabaseError.treeRefusalMessage("clearlist_tree: trips go three levels deep",
                                                                                                       hint: "too_deep"))
        #expect(deep.isTreeRefusal && deep.treeRefusalReason == "too_deep" && !deep.isStopWithBillsRefusal)
        #expect(SupabaseError.httpError(statusCode: 400, message: "clearlist_tree: refused").treeRefusalReason == nil)
        #expect(!SupabaseError.httpError(statusCode: 403, message: "Forbidden [has_bills]").isStopWithBillsRefusal)
    }

    @Test func aStopWithBillsCantMoveOutOfItsTrip() async throws {
        let device = try TripBillsDevice()
        defer { device.remove() }
        let root = device.trip(role: "owner")
        let rome = device.stop("Rome", under: root)
        device.tree.put(root.id, name: "Italy", parent: nil, root: nil)
        device.tree.put(rome.id, name: "Rome", parent: root.id, root: root.id)
        try await device.start()
        let romeID = rome.id

        // The server keeps it (its bills aren't on this device yet): nothing changes, and the reason is given.
        device.tree.refusedPatches[lower(romeID)] = SupabaseError.stopHasBillsHint
        do {
            try await device.engine.moveStopOutOfSharedTrip(rome)
            Issue.record("The stop moved out")
        } catch SharedListError.stopHasBills {
            #expect(TripMoveOut.message(for: SharedListError.stopHasBills) == "This stop has bills, so it can't move out of the trip.")
        }
        #expect(rome.id == romeID && rome.parentListID == root.id && rome.rootListID == root.id && rome.isSharedRemotely)
        #expect(device.tree.row(romeID)?["parent_list_id"] as? String == lower(root.id))

        // Holding some of its bills, the device says so without asking the server.
        device.tree.refusedPatches = [:]
        try await device.bills.createBill(on: romeID)
        device.tree.clearLog()
        do {
            try await device.engine.moveStopOutOfSharedTrip(rome)
            Issue.record("The stop moved out")
        } catch SharedListError.stopHasBills {}
        #expect(device.tree.count("PATCH /rest/v1/grocery_lists") == 0)
        #expect(rome.parentListID == root.id && device.tree.row(romeID)?["parent_list_id"] as? String == lower(root.id))
        // Any other failure keeps the old explanation.
        #expect(TripMoveOut.message(for: URLError(.notConnectedToInternet)) == "Connect to the internet to move a stop out of a shared trip.")
    }

    @Test func aBackupThatCantMoveAStopBacksUpTheRest() async throws {
        let (container, context) = try billContext()
        _ = container
        let root = personalTrip(in: context)
        let rome = personalStop("Rome", under: root, in: context)
        let plan = ListItem(name: "Colosseum")
        context.insert(plan)
        plan.list = rome
        try context.save()
        let romeID = rome.id.uuidString
        let refusal = SupabaseError.httpError(statusCode: 400, message: SupabaseError.treeRefusalMessage(
            "clearlist_tree: a list with bills can't change trips", hint: SupabaseError.stopHasBillsHint))
        var sent: [[[String: Any]]] = []
        var items: [[String: Any]] = []
        // The server keeps Rome where it is (a stale copy's shape, or bills elsewhere): any row moving it is refused.
        let uploader = SupabaseSyncService.Uploader(lists: { rows in
            if rows.contains(where: { ($0["id"] as? String) == romeID && $0["parent_list_id"] != nil }) { throw refusal }
            sent.append(rows)
        }, items: { items += $0 })
        var uploaded: [String: String] = [:]
        func backUp() async {
            await SupabaseSyncService.upload(SupabaseSyncService.backupSnapshots(of: [root, rome], scope: "acct", userID: tripOwner,
                                                                                uploaded: uploaded),
                                             uploaded: &uploaded, using: uploader)
        }

        await backUp()
        let row = try #require(sent.flatMap { $0 }.last { ($0["id"] as? String) == romeID })
        #expect(SyncedListMetadata.structureColumnNames.allSatisfy { row[$0] == nil }, "Its shape stays the server's")
        #expect(row["name"] as? String == "Rome", "The rest of the row still backs up")
        #expect(items.contains { ($0["name"] as? String) == "Colosseum" }, "So do its plans")
        #expect(uploaded[romeID] != nil && uploaded[root.id.uuidString] != nil)

        // It isn't sent again (and refused again) at every foreground; only once it changes.
        sent = []
        items = []
        await backUp()
        #expect(sent.isEmpty && items.isEmpty)
        rome.name = "Roma"
        await backUp()
        #expect(sent.flatMap { $0 }.contains { ($0["id"] as? String) == romeID && $0["name"] as? String == "Roma" })
    }

    // MARK: S4: a list that leaves the device's synced set forgets its bills

    @Test func aStopRemovedFromTheTreeForgetsItsBills() async throws {
        let device = try TripBillsDevice()
        defer { device.remove() }
        let root = device.trip(role: "editor", owner: tripOwner)
        let rome = device.stop("Rome", under: root, order: 0)
        let naples = device.stop("Naples", under: root, order: 1)
        device.tree.put(root.id, name: "Italy", parent: nil, root: nil, owner: tripOwner)
        device.tree.put(rome.id, name: "Rome", parent: root.id, root: root.id, owner: tripOwner)
        device.tree.put(naples.id, name: "Naples", parent: root.id, root: root.id, owner: tripOwner)
        device.tree.members[lower(root.id)] = [["id": "m1", "list_id": lower(root.id), "user_id": device.me, "role": "editor"]]
        try await device.start()
        let romeID = rome.id, naplesID = naples.id
        let romeBill = try await device.bills.createBill(on: romeID)
        let naplesBill = try await device.bills.createBill(on: naplesID)
        await device.store.refresh(listIDs: [romeID, naplesID])
        try device.queueClaim(on: romeBill)
        try device.queueClaim(on: naplesBill)
        await device.store.settle()
        #expect(FileManager.default.fileExists(atPath: device.cacheFile(romeID).path))
        #expect(Set(device.store.outbox.map(\.listID)) == [romeID, naplesID])

        // The owner moves Rome out of the trip; this member's next tree pull removes it, while a pull of the trip's
        // bills is under way.
        device.tree.lists[lower(romeID)] = nil
        device.holdsBillPulls = true
        let store = device.store
        let pull = Task { await store.refresh(listIDs: [romeID, naplesID]) }
        await device.untilBillPullIsHeld()
        await device.engine.reconcileUnit(root.id)
        await device.engine.settle()
        #expect(device.list(romeID) == nil, "The member's copy of Rome is gone")
        device.holdsBillPulls = false
        await pull.value
        await device.store.settle()

        #expect(device.store.bills(listID: romeID).isEmpty, "Off the trip, Rome's bills go from memory")
        #expect(!FileManager.default.fileExists(atPath: device.cacheFile(romeID).path), "and from the cache")
        #expect(device.store.outbox.map(\.listID) == [naplesID], "and from the outbox")
        #expect(device.store.bills(listID: naplesID).map(\.id) == [naplesBill.id], "Naples's stay")
    }

    @Test func stopSharingATripForgetsItsBills() async throws {
        let device = try TripBillsDevice()
        defer { device.remove() }
        let root = device.trip(role: "owner")
        let rome = device.stop("Rome", under: root)
        device.tree.put(root.id, name: "Italy", parent: nil, root: nil)
        device.tree.put(rome.id, name: "Rome", parent: root.id, root: root.id)
        try await device.start()
        let old = [root.id, rome.id]
        let rootBill = try await device.bills.createBill(on: root.id)
        try await device.bills.createBill(on: rome.id)
        await device.store.refresh(listIDs: old)
        try device.queueClaim(on: rootBill)
        await device.store.settle()
        #expect(old.allSatisfy { FileManager.default.fileExists(atPath: device.cacheFile($0).path) } && device.store.outbox.count == 1)

        try await device.engine.stopSharing(root)
        #expect(root.id != old[0] && rome.id != old[1] && !root.isSharedRemotely, "Personal copies under new ids")
        for id in old {
            #expect(device.store.bills(listID: id).isEmpty && !FileManager.default.fileExists(atPath: device.cacheFile(id).path))
        }
        #expect(device.store.outbox.isEmpty, "A queued claim no longer lands on the unshared rows")
    }

    // MARK: S5: personal bills follow a list that takes new ids

    @Test func personalBillsFollowAListThatTakesNewIDs() throws {
        let (container, context) = try billContext()
        _ = container
        let root = personalTrip(in: context)
        let rome = personalStop("Rome", under: root, order: 0, in: context)
        let naples = personalStop("Naples", under: root, order: 1, in: context)
        try personalBill("Trattoria", on: rome.id, in: context)
        try personalBill("Gelato", on: root.id, in: context)
        try personalBill("Pizzeria", on: naples.id, in: context)
        let elsewhere = try personalBill("Elsewhere", on: UUID(), in: context)
        try context.save()
        let store = LocalBillStore(context: context)
        let oldRoot = root.id, oldRome = rome.id, oldNaples = naples.id

        // Stop Sharing's (and re-adoption's) re-id.
        let map = TripTreeEdits.reidentify([root, rome, naples])
        #expect(map[oldRome] == rome.id && rome.id != oldRome && rome.rootListID == root.id)
        #expect(store.bills(listID: rome.id).map(\.merchant) == ["Trattoria"] && store.bills(listID: oldRome).isEmpty)
        #expect(store.bills(listID: root.id).map(\.merchant) == ["Gelato"] && store.bills(listID: oldRoot).isEmpty)
        #expect(store.bill(id: elsewhere.id)?.listID == elsewhere.listID, "Another list's bill stays where it is")

        // A detach (moved out, refused, moved away) too.
        let detached = naples.id
        TripTreeSync.detach([naples])
        #expect(naples.id != detached && naples.id != oldNaples)
        #expect(store.bills(listID: naples.id).map(\.merchant) == ["Pizzeria"] && store.bills(listID: detached).isEmpty)

        // So the trip's Bills (n) still finds them.
        let billLists = try context.fetch(FetchDescriptor<Bill>()).map(\.listID)
        #expect(TripBills.count(scope: TripBills.scope(of: root, in: [root, rome]), isShared: false, sharedBills: { _ in [] },
                                personalListIDs: billLists) == 2)
    }

    @Test func aStoreWithoutBillsStillTakesNewIDs() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let list = ClearList(name: "Italy")
        context.insert(list)
        let old = list.id
        #expect(TripTreeEdits.reidentify([list])[old] == list.id && list.id != old)
    }
}
