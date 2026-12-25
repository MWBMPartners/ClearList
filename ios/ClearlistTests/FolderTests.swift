//
//  FolderTests.swift
//  ClearlistTests
//
//  Any list in any folder (docs/groups/DESIGN.md D46): the ones the server can't hold there stay for this person. The
//  server is `TreeServer`, with the live server's rule for `group_id`. Android: `FolderTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite(.serialized) final class FolderTests {
    private let device: TreeDevice
    private nonisolated let scope: String

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    /// A list of this account: personal, or shared and in `role`.
    private func list(_ name: String, role: String? = nil, layout: String? = nil) -> ClearList {
        let list = ClearList(name: name, emoji: "🛒")
        list.layout = layout
        list.backupAccountScope = scope
        if let role {
            list.isSharedRemotely = true
            list.sharedAccountScope = scope
            list.shareRole = role
            list.shareOwnerId = role == "owner" ? scope : "someone-else"
            device.server.put(list.id, name: name, parent: nil, root: nil, owner: role == "owner" ? nil : "someone-else", layout: layout)
        }
        device.context.insert(list)
        return list
    }

    private func folder(_ name: String, shared: Bool = false) -> ClearList {
        list(name, role: shared ? "owner" : nil, layout: GroupLayout.group)
    }

    private func folder(of list: ClearList) -> UUID? {
        let all = (try? device.context.fetch(FetchDescriptor<ClearList>())) ?? []
        return GroupTree.folder(of: list, among: GroupTree.folderIDs(in: all))
    }

    /// Saves, lets everything be sent, and takes the server's row again.
    private func sync(_ list: ClearList) async throws {
        try device.context.save()
        await device.engine.settle()
        await device.engine.reconcileUnit(list.treeRootID)
        await device.engine.settle()
    }

    private var sentFolders: [String] {
        device.server.writes.flatMap { ($0.body as? [[String: Any]]) ?? [($0.body as? [String: Any]) ?? [:]] }
            .compactMap { $0["group_id"] as? String }
    }

    // MARK: A private folder

    /// What went wrong for the owner: the server has no such folder, so it refuses the row, and the list came back out.
    @Test func aRowThatNamesAFolderTheServerLacksIsRefusedAndComesBackOut() async throws {
        let shared = list("Costco", role: "owner"), home = folder("Home")
        try await device.start()
        shared.groupID = home.id
        try await sync(shared)
        #expect(!sentFolders.isEmpty && shared.groupID == nil)
    }

    @Test(arguments: ["owner", "editor", "viewer"], [nil, TripLayout.itinerary])
    func aSharedListOrTripStaysInAPrivateFolderAndTheServerNeverHears(role: String, layout: String?) async throws {
        let shared = list("Costco", role: role, layout: layout), home = folder("Home")
        shared.rules = .chores
        try await device.start()
        try await device.engine.moveList(shared, into: home)
        try await sync(shared)
        #expect(folder(of: shared) == home.id && shared.groupID == nil)
        #expect(sentFolders.isEmpty && shared.rules == .chores)
        // Renamed later, which sends the row again.
        if role != "viewer" { shared.name = "Costco run"; shared.markAsUpdated() }
        try await sync(shared)
        #expect(folder(of: shared) == home.id && sentFolders.isEmpty)
    }

    @Test func aPersonalListGoesInThroughItsRowAndAPersonalTripDoesNot() async throws {
        let shop = list("Shop"), rome = list("Rome", layout: TripLayout.itinerary), home = folder("Home")
        try await device.start()
        for one in [shop, rome] { try await device.engine.moveList(one, into: home) }
        #expect(shop.groupID == home.id && shop.folderID == nil && shop.followsGroupRules)
        #expect(rome.groupID == nil && rome.folderID == home.id)
        #expect(GroupTree.lists(in: home.id, from: [home, shop, rome]).map(\.name) == ["Rome", "Shop"])
        try await device.engine.removeFromGroup(rome)
        try await device.engine.removeFromGroup(shop)
        #expect(folder(of: rome) == nil && folder(of: shop) == nil)
    }

    @Test func aListInAPrivateFolderCanBeSharedOnItsOwnAndStaysThere() async throws {
        let shop = list("Shop"), home = folder("Home")
        try await device.start()
        try await device.engine.moveList(shop, into: home)
        _ = try await device.engine.shareList(shop)
        try await sync(shop)
        #expect(shop.isSharedRemotely && folder(of: shop) == home.id && sentFolders.isEmpty)
    }

    @Test func aListThatBecomesATripStaysInItsPrivateFolder() async throws {
        let rome = list("Rome"), home = folder("Home")
        try await device.engine.moveList(rome, into: home)
        #expect(TripTreeEdits.makeTrip(rome) && rome.groupID == nil && folder(of: rome) == home.id)
        #expect(TripTreeEdits.turnBackIntoList(rome, in: [rome]) && folder(of: rome) == home.id)
    }

    /// The server refuses a trip in a folder it shares, so the list isn't offered to become one.
    @Test func aListInASharedFolderIsNotMadeATrip() {
        let shop = list("Shop", role: "owner"), team = folder("Team", shared: true)
        #expect(shop.canBecomeTrip)
        shop.groupID = team.id
        #expect(!shop.canBecomeTrip && !TripTreeEdits.makeTrip(shop) && shop.layout == nil)
    }

    // MARK: From folder to folder

    @Test func aListMovesStraightFromOneFolderToAnother() async throws {
        let shop = list("Shop"), costco = list("Costco", role: "owner")
        let home = folder("Home"), work = folder("Work"), family = folder("Family", shared: true)
        try await device.start()
        for one in [shop, costco] {
            try await device.engine.moveList(one, into: home)
            try await device.engine.moveList(one, into: work)
            #expect(folder(of: one) == work.id)
            try await device.engine.moveList(one, into: family)
            #expect(one.groupID == family.id && one.folderID == nil)
            #expect(device.server.string(device.server.row(one.id), "group_id") == family.id.uuidString.lowercased())
            try await device.engine.moveList(one, into: home)
            #expect(folder(of: one) == home.id && one.groupID == nil)
            #expect(device.server.string(device.server.row(one.id), "group_id") == nil)
        }
    }

    /// The backup: the server takes a list into a second folder only once it is out of the first.
    @Test func aBackedUpListFollowsToItsNewFolder() async throws {
        let shop = list("Shop"), home = folder("Home"), work = folder("Work")
        var stored: String?
        let uploader = SupabaseSyncService.Uploader(lists: { rows in
            for row in rows where row["id"] as? String == shop.id.uuidString {
                guard row.keys.contains("group_id") else { continue }
                let next = (row["group_id"] as? String)?.lowercased()
                if let stored, let next, stored != next {
                    throw SupabaseError.httpError(statusCode: 400, message: SupabaseError.treeRefusalMessage("clearlist_tree: x", hint: "in_other_group"))
                }
                stored = next
            }
        }, items: { _ in })
        var uploaded: [String: String] = [:]
        for place in [home, work] {
            try await device.engine.moveList(shop, into: place)
            await SupabaseSyncService.upload(SupabaseSyncService.backupSnapshots(of: [home, work, shop], scope: scope, userID: scope, uploaded: uploaded),
                                             uploaded: &uploaded, using: uploader)
            #expect(stored == place.id.uuidString.lowercased())
        }
    }

    // MARK: A shared folder

    @Test func aSharedFolderKeepsWhatItsPeopleCannotBeGivenForThisPersonOnly() async throws {
        let theirs = list("Theirs", role: "editor"), rome = list("Rome", role: "owner", layout: TripLayout.itinerary)
        let family = folder("Family", shared: true)
        try await device.start()
        for one in [theirs, rome] {
            try await device.engine.moveList(one, into: family)
            try await sync(one)
            #expect(folder(of: one) == family.id && one.groupID == nil)
        }
        #expect(sentFolders.isEmpty && device.server.count("POST /rest/v1/rpc/clearlist_group_add_list") == 0)
    }

    @Test func sharingAFolderGivesItsPeopleTheListsThisPersonOwns() async throws {
        let shop = list("Shop"), costco = list("Costco", role: "owner"), theirs = list("Theirs", role: "editor")
        let rome = list("Rome", layout: TripLayout.itinerary), home = folder("Home")
        try await device.start()
        for one in [shop, costco, theirs, rome] { try await device.engine.moveList(one, into: home) }
        _ = try await device.engine.shareGroup(home)
        await device.engine.settle()
        for one in [shop, costco] { #expect(device.server.string(device.server.row(one.id), "group_id") == home.id.uuidString.lowercased()) }
        #expect(costco.groupID == home.id && costco.folderID == nil)
        #expect([theirs, rome].allSatisfy { $0.groupID == nil && $0.folderID == home.id })
        #expect(!rome.isSharedRemotely && device.server.row(rome.id) == nil)
    }

    // MARK: Leaving

    @Test func deletingAFolderKeepsEveryListInIt() throws {
        let shop = list("Shop"), costco = list("Costco", role: "owner"), home = folder("Home")
        GroupEdits.addPersonal([shop, costco], to: home)
        let all = try device.context.fetch(FetchDescriptor<ClearList>())
        #expect(GroupTree.standalone(all).isEmpty && GroupTree.lists(in: home.id, from: all).count == 2)
        GroupEdits.delete(home, deletingLists: false, among: all, in: device.context) { _ in }
        #expect([shop, costco].allSatisfy { $0.groupID == nil && $0.folderID == nil })
    }

    @Test func aFolderThatIsNotOnThisDeviceDoesNotHideItsLists() {
        let lent = list("Lent", role: "editor"), home = folder("Home")
        lent.groupID = UUID()   // Its owner's folder, which this person can't see (D8).
        #expect(folder(of: lent) == nil)
        GroupEdits.addPersonal([lent], to: home)
        #expect(folder(of: lent) == home.id && lent.groupID != nil)
        lent.leaveFolder()
        #expect(folder(of: lent) == nil && lent.groupID != nil)
    }

    @Test func anArchivedFolderTakesItsListsWithIt() {
        let costco = list("Costco", role: "owner"), home = folder("Home"), loose = list("Loose")
        GroupEdits.addPersonal([costco], to: home)
        GroupEdits.archive(home)
        let sections = GroupTree.archiveSections(archived: [home], all: [home, costco, loose])
        #expect(sections.count == 1 && sections[0].lists.map(\.name) == ["Costco"])
        #expect(GroupTree.folder(of: costco, among: GroupTree.folderIDs(in: [home, costco])) == home.id)
    }
}
