//
//  ListAssignmentsTests.swift
//  ClearlistTests
//
//  Who's getting what: the people a list offers, giving items out, sharing
//  out and taking turns, the "yours" count, the assignee's sync fields, and
//  recurring resets that keep assignments.
//

import Testing
import Foundation
import SwiftData
@testable import Clearlist

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, HouseholdMember.self, configurations: config)
    return (container, ModelContext(container))
}

private func person(_ name: String, userID: String? = nil, isMe: Bool = false) -> AssignablePerson {
    AssignablePerson(name: name, userID: userID, colorHex: "#2DD4BF", isMe: isMe)
}

private func member(_ userID: String, _ name: String?, role: String = "editor") -> ListShareMember {
    ListShareMember(id: UUID().uuidString, listId: UUID().uuidString, userId: userID, role: role, displayName: name)
}

private func list(_ names: [(String, AisleCategory)], in context: ModelContext, shared: Bool = false) -> ClearList {
    let list = ClearList(name: "Party", emoji: "🎉", listType: .grocery, accentColorHex: "#FF2D55")
    list.isSharedRemotely = shared
    context.insert(list)
    for (index, spec) in names.enumerated() {
        let item = ListItem(name: spec.0, category: spec.1, sortOrder: index)
        item.list = list
        context.insert(item)
    }
    return list
}

private func item(_ list: ClearList, _ name: String) -> ListItem? {
    list.items.first { $0.name == name }
}

@MainActor
@Suite struct ListAssignmentsTests {

    // MARK: People

    @Test func sharedListOffersMeThenOwnerThenMembersThenHouseholdNames() throws {
        let (container, context) = try makeContext()
        _ = container
        let party = list([("Cake", .bakery)], in: context, shared: true)
        let household = [HouseholdMember(name: "You", isCurrentUser: true), HouseholdMember(name: "Lily"),
                         HouseholdMember(name: "sam")]
        let members = [member("B-ID", "Sam"), member("A-ID", "Olive", role: "owner"), member("ME-ID", "Xavier")]
        let people = ListAssignments.people(for: party, members: members, household: household,
                                            myUserID: "me-id", myName: "Xavier")
        #expect(people.map(\.name) == ["Xavier", "Olive", "Sam", "Lily"])
        #expect(people.map(\.isMe) == [true, false, false, false])
        #expect(people[0].displayName == "You")
        #expect(people.map(\.userID) == ["me-id", "a-id", "b-id", nil])
        // Colours for members are the same on every device.
        #expect(people[1].colorHex == AssignablePerson.colorHex(for: "u:a-id"))
    }

    @Test func membersNotLoadedYetStillIncludeMeAndAnyoneAnItemNames() throws {
        let (container, context) = try makeContext()
        _ = container
        let party = list([("Cake", .bakery), ("Crisps", .snacks)], in: context, shared: true)
        item(party, "Cake")?.assign(to: person("Dana", userID: "D-ID"))
        let people = ListAssignments.people(for: party, members: [], household: [], myUserID: "ME", myName: nil)
        #expect(people.map(\.name) == ["Me", "Dana"])
        #expect(people.first?.userID == "me")
    }

    @Test func personalListOffersTheHouseholdWithYouFirst() throws {
        let (container, context) = try makeContext()
        _ = container
        let chores = list([("Hoover", .other)], in: context)
        let household = [HouseholdMember(name: "Lily", colorHex: "#FF6B6B"), HouseholdMember(name: "Mum", isCurrentUser: true)]
        let people = ListAssignments.people(for: chores, members: [member("x", "Stranger")], household: household,
                                            myUserID: "x", myName: "Stranger")
        #expect(people.map(\.name) == ["Mum", "Lily"])
        #expect(people.map(\.isMe) == [true, false])
        #expect(people[1].colorHex == "#FF6B6B")
        #expect(ListAssignments.offersAssigning(on: chores, people: people))
        // Nobody in the household yet: just "You", and no row buttons.
        let alone = ListAssignments.people(for: chores, members: [], household: [], myUserID: nil, myName: nil)
        #expect(alone.map(\.displayName) == ["You"])
        #expect(!ListAssignments.offersAssigning(on: chores, people: alone))
    }

    // MARK: Giving items out

    @Test func assigningWritesNameAndAccountAndIdentityIgnoresCase() {
        let cake = ListItem(name: "Cake")
        #expect(cake.assigneeKey == nil)
        cake.assign(to: person(" Sam ", userID: "ABC"))
        #expect(cake.assignedTo == "Sam")
        #expect(cake.assignedToUserID == "abc")
        #expect(cake.assigneeKey == person("Samuel", userID: "abc").id)
        cake.assign(to: person("Lily"))
        #expect(cake.assignedToUserID == nil)
        #expect(cake.assigneeKey == person("LILY").id)
        cake.assign(to: nil)
        #expect(cake.assignedTo == nil && cake.assigneeKey == nil)
    }

    @Test func filterAndProgressFollowTheAssignee() {
        let lily = person("Lily")
        let items = [ListItem(name: "A"), ListItem(name: "B", isChecked: true), ListItem(name: "C")]
        items[0].assign(to: lily)
        items[1].assign(to: lily)
        #expect(PersonFilter.person(lily.id).includes(items[0]))
        #expect(!PersonFilter.person(lily.id).includes(items[2]))
        #expect(PersonFilter.nobody.includes(items[2]))
        #expect(PersonFilter.everyone.includes(items[1]))
        #expect(ListAssignments.progress(of: lily.id, in: items) == (1, 2))
        #expect(ListAssignments.progress(of: nil, in: items) == (0, 1))
    }

    @Test func addingSomeoneReusesAnExistingNameOrJoinsTheHousehold() throws {
        let (container, context) = try makeContext()
        _ = container
        let existing = person("Lily")
        #expect(ListAssignments.addPerson(named: " lily ", to: [existing], in: context) == existing)
        #expect(ListAssignments.addPerson(named: "   ", to: [existing], in: context) == nil)
        let max = ListAssignments.addPerson(named: "Max", to: [existing], in: context)
        #expect(max?.name == "Max" && max?.userID == nil && max?.isMe == false)
        #expect(try context.fetch(FetchDescriptor<HouseholdMember>()).map(\.name) == ["Max"])
    }

    // MARK: Share out

    @Test func evenlyDealsOneEachToWhoeverHasLeast() throws {
        let (container, context) = try makeContext()
        _ = container
        let party = list([("A", .produce), ("B", .produce), ("C", .dairy), ("D", .dairy), ("E", .snacks)], in: context)
        let you = person("You", isMe: true), sam = person("Sam")
        // Sam already has one item, so the five new ones go 3 to you, 2 to Sam.
        let kept = ListItem(name: "Kept")
        kept.assign(to: sam)
        let plan = ListAssignments.shareOut(party.items, among: [you, sam], keeping: [kept], strategy: .evenly, aisleOrder: [])
        #expect(plan.count == 5)
        #expect(plan.values.filter { $0 == you }.count == 3)
        #expect(plan.values.filter { $0 == sam }.count == 2)
    }

    @Test func byAisleKeepsWholeAislesTogether() throws {
        let (container, context) = try makeContext()
        _ = container
        let party = list([("Apples", .produce), ("Pears", .produce), ("Milk", .dairy), ("Crisps", .snacks)], in: context)
        let you = person("You", isMe: true), sam = person("Sam")
        let plan = ListAssignments.shareOut(party.items, among: [you, sam], strategy: .byCategory,
                                            aisleOrder: [.produce, .dairy, .snacks])
        let byName = Dictionary(uniqueKeysWithValues: party.items.map { ($0.name, plan[$0.id]?.name) })
        #expect(byName["Apples"] == byName["Pears"])
        #expect(byName["Apples"] == "You")
        #expect(byName["Milk"] == "Sam")
        #expect(byName["Crisps"] == "Sam")
        #expect(ListAssignments.shareOut(party.items, among: [], strategy: .evenly, aisleOrder: []).isEmpty)
    }

    // MARK: Take turns

    @Test func takingTurnsMovesEveryonesItemsOnByOne() {
        let lily = person("Lily"), sam = person("Sam"), max = person("Max")
        let hoover = ListItem(name: "Hoover"), dishes = ListItem(name: "Dishes"), bins = ListItem(name: "Bins")
        let free = ListItem(name: "Free")
        hoover.assign(to: lily)
        dishes.assign(to: sam)
        bins.assign(to: sam)
        // Max has nothing, so the rota is Lily → Sam → Lily.
        let plan = ListAssignments.takeTurns([hoover, dishes, bins, free], people: [lily, sam, max])
        #expect(plan?[hoover.id] == sam)
        #expect(plan?[dishes.id] == lily)
        #expect(plan?[bins.id] == lily)
        #expect(plan?[free.id] == nil)
        dishes.assign(to: lily)
        bins.assign(to: lily)
        #expect(ListAssignments.takeTurns([hoover, dishes, bins], people: [lily, sam]) == nil)
    }

    // MARK: Yours

    @Test func yoursCountsOpenItemsByAccountOrHouseholdName() throws {
        let (container, context) = try makeContext()
        _ = container
        let party = list([("Cake", .bakery), ("Crisps", .snacks), ("Dip", .snacks)], in: context, shared: true)
        item(party, "Cake")?.assign(to: person("Xavier", userID: "ME"))
        item(party, "Crisps")?.assign(to: person("Xavier", userID: "me"))
        item(party, "Crisps")?.toggleChecked()
        item(party, "Dip")?.assign(to: person("You"))
        #expect(ListAssignments.openItemsForMe(on: party, myUserID: "me", myHouseholdName: "You") == 1)
        #expect(ListAssignments.openItemsForMe(on: party, myUserID: nil, myHouseholdName: "You") == 0)
        party.isSharedRemotely = false
        #expect(ListAssignments.openItemsForMe(on: party, myUserID: "me", myHouseholdName: nil) == 1)
    }

    // MARK: Sync

    @Test func assigneeSyncsAsOneFieldAndOnlyWhenSet() throws {
        let cake = ListItem(name: "Cake")
        let unassigned = SyncedItemFields(cake)
        #expect(unassigned.fullBodyFields["assignee_id"] == nil)
        #expect(unassigned.fullBodyFields["assignee_name"] == nil)

        cake.assign(to: person("Sam", userID: "S-ID"))
        let sam = SyncedItemFields(cake)
        #expect(sam.fullBodyFields["assignee_id"] as? String == "s-id")
        #expect(sam.fullBodyFields["assignee_name"] as? String == "Sam")
        let patch = sam.changes(since: unassigned)
        #expect(patch["assignee_id"] as? String == "s-id")
        #expect(patch["assignee_name"] as? String == "Sam")
        let cleared = unassigned.changes(since: sam)
        #expect(cleared["assignee_id"] is NSNull && cleared["assignee_name"] is NSNull)

        // A collaborator renamed the item while this device gave it to Lily: both survive.
        var remote = unassigned
        remote.name = "Chocolate cake"
        cake.assign(to: person("Lily"))
        let merged = remote.merging(localEdits: SyncedItemFields(cake), since: unassigned)
        #expect(merged.name == "Chocolate cake")
        #expect(merged.assigneeName == "Lily" && merged.assigneeID == nil)

        let copy = ListItem(name: "Cake")
        merged.apply(to: copy)
        #expect(copy.assignedTo == "Lily" && copy.assignedToUserID == nil)
    }

    @Test func remoteRowsReadTheAssigneeAndOlderServersSendNone() throws {
        let base = """
        "id":"\(UUID().uuidString)","list_id":"\(UUID().uuidString)","name":"Cake","emoji":"🎂","quantity":1,
        "unit":"each","category":"bakery","sort_order":0,"is_checked":false,"updated_at":"2026-10-17T09:00:00Z"
        """
        let row = "{\(base),\"assignee_id\":\"A-ID\",\"assignee_name\":\"Olive\"}"
        let remote = try JSONDecoder().decode(RemoteListItem.self, from: Data(row.utf8))
        let fields = SyncedItemFields(remote, fallback: ListItem(name: "Cake"))
        #expect(fields.assigneeID == "a-id" && fields.assigneeName == "Olive")
        let legacy = try JSONDecoder().decode(RemoteListItem.self, from: Data("{\(base)}".utf8))
        #expect(legacy.assigneeID == nil && legacy.assigneeName == nil)
    }

    // MARK: Recurring resets

    @Test func resetUnticksOnlyEarlierTicksAndKeepsWhoDoesWhat() throws {
        let (container, context) = try makeContext()
        _ = container
        let chores = list([("Hoover", .other), ("Bins", .other)], in: context)
        let due = Date(timeIntervalSince1970: 1_800_000_000)
        let hoover = try #require(item(chores, "Hoover")), bins = try #require(item(chores, "Bins"))
        hoover.assign(to: person("Lily"))
        hoover.toggleChecked()
        hoover.checkedAt = due.addingTimeInterval(-60)
        bins.toggleChecked()
        bins.checkedAt = due.addingTimeInterval(60)   // already this cycle
        chores.resetForNewCycle(due: due, now: due.addingTimeInterval(120))
        #expect(!hoover.isChecked && hoover.assignedTo == "Lily")
        #expect(bins.isChecked)
        // The same reset again (the owner's other device) changes nothing.
        chores.resetForNewCycle(due: due, now: due.addingTimeInterval(180))
        #expect(bins.isChecked)
    }

    @Test func latestResetDateSkipsToTheMostRecentMissedCycle() {
        let chores = ClearList(name: "Chores", emoji: "🧹", listType: .todo, accentColorHex: "#34C759")
        chores.recurrence = .daily
        chores.recurrenceHour = 8
        chores.recurrenceMinute = 0
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        let start = Date(timeIntervalSince1970: 1_800_000_000)   // 2027-01-15 08:00 UTC
        let now = start.addingTimeInterval(3 * 86_400 + 3_600)
        #expect(chores.latestResetDate(after: start, now: now, calendar: calendar) == start.addingTimeInterval(3 * 86_400))
        #expect(chores.latestResetDate(after: start, now: start.addingTimeInterval(60), calendar: calendar) == nil)
    }
}

// MARK: - IOS-T21: what the item hooks send on a shared list (a real engine: `TreeDevice`, TripTreeEngineTests.swift)

@MainActor
@Suite(.serialized) final class SharedItemHookTests {
    private let device: TreeDevice
    private nonisolated let scope: String
    private static let owner = "00000000-0000-0000-0000-0000000000a1"

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    /// A shared list this account edits, with one item pulled from the server (so it has the server's baseline).
    private func pulledItem() async throws -> (ClearList, ListItem) {
        let list = device.sharedList("Party", role: "editor", owner: Self.owner)
        device.server.put(list.id, name: "Party", parent: nil, root: nil, owner: Self.owner, layout: nil)
        let cakeID = UUID()
        device.server.putItem(cakeID, name: "Cake", in: list.id, by: Self.owner)
        device.server.answersItemPatches()
        try await device.start()
        await device.engine.reconcileUnit(list.id)
        await device.engine.settle()
        device.server.clearLog()
        return (list, try #require(list.items.first { $0.id == cakeID }))
    }

    /// The feed entries sent (`list_activity` bodies), in order.
    private var feed: [[String: Any]] {
        device.server.writes.filter { $0.path == "/rest/v1/list_activity" }.compactMap { $0.body as? [String: Any] }
    }

    /// Giving an item to someone sends the assignee's account and name together and nothing else (one PATCH, even
    /// with the autosave straight after), and one feed entry: "assigned" to that person, "claimed" when it's this
    /// account, "unassigned" when it's nobody.
    @Test func assignSendsAssigneePairOnly() async throws {
        let (list, cake) = try await pulledItem()
        cake.assign(to: AssignablePerson(name: "Olive", userID: "OLIVE-ID", colorHex: "#2DD4BF", isMe: false))
        device.engine.itemAssigned(cake, in: list)
        try device.context.save()
        await device.engine.settle()
        #expect(device.server.itemPatches.map { $0 as NSDictionary } == [["assignee_id": "olive-id", "assignee_name": "Olive"]])
        #expect(feed.map { $0["action"] as? String } == ["assigned"])
        #expect(feed.first?["target_name"] as? String == "Olive" && feed.first?["item_name"] as? String == "Cake")
        #expect(feed.first?["list_id"] as? String == list.id.uuidString && feed.first?["user_id"] as? String == scope)

        device.server.clearLog()
        cake.assign(to: AssignablePerson(name: "Me", userID: scope.uppercased(), colorHex: "#2DD4BF", isMe: true))
        device.engine.itemAssigned(cake, in: list)
        cake.assign(to: nil)
        device.engine.itemAssigned(cake, in: list)
        try device.context.save()
        await device.engine.settle()
        #expect(feed.map { $0["action"] as? String } == ["claimed", "unassigned"])
        #expect(feed.allSatisfy { $0["target_name"] == nil })
        #expect(device.server.itemPatches.last.map { $0 as NSDictionary } == ["assignee_id": NSNull(), "assignee_name": NSNull()])
        #expect(device.server.count("POST /rest/v1/list_items") == 0)
    }

    /// Ticking sends the check group (whether, who and when) and nothing else, with one "checked" entry; unticking
    /// clears the group, with one "unchecked". Each is one PATCH, whatever the autosave does.
    @Test func toggleSendsCheckGroupOnly() async throws {
        let (list, cake) = try await pulledItem()
        cake.toggleChecked(by: "Me")
        device.engine.itemToggled(cake, in: list)
        try device.context.save()
        await device.engine.settle()
        let tick = try #require(device.server.itemPatches.first)
        #expect(device.server.itemPatches.count == 1 && Set(tick.keys) == ["is_checked", "checked_by", "checked_at"])
        #expect(tick["is_checked"] as? Bool == true && tick["checked_by"] as? String == "Me")
        let checkedAt = try #require(SupabaseTimestamp.parse(tick["checked_at"] as? String))
        #expect(abs(checkedAt.timeIntervalSinceNow) < 120)

        cake.toggleChecked()
        device.engine.itemToggled(cake, in: list)
        try device.context.save()
        await device.engine.settle()
        #expect(device.server.itemPatches.count == 2)
        #expect(device.server.itemPatches.last.map { $0 as NSDictionary } == ["is_checked": false, "checked_by": NSNull(), "checked_at": NSNull()])
        #expect(feed.map { $0["action"] as? String } == ["checked", "unchecked"])
        #expect(device.server.count("POST /rest/v1/list_items") == 0)
    }

    /// A new item is one insert (the whole row, with who added it) and one "added" entry; a list the account can't
    /// see sends nothing.
    @Test func addSendsOneInsertAndOneEntry() async throws {
        let (list, _) = try await pulledItem()
        let crisps = ListItem(name: "Crisps", emoji: "🥔")
        device.context.insert(crisps)
        crisps.list = list
        device.engine.itemAdded(crisps, in: list)
        try device.context.save()
        await device.engine.settle()
        let inserts = device.server.writes.filter { $0.method == "POST" && $0.path == "/rest/v1/list_items" }
        let row = try #require((inserts.first?.body as? [[String: Any]])?.first)
        #expect(inserts.count == 1 && device.server.itemPatches.isEmpty)
        #expect((row["id"] as? String)?.lowercased() == crisps.id.uuidString.lowercased())
        #expect((row["list_id"] as? String)?.lowercased() == list.id.uuidString.lowercased())
        #expect(row["name"] as? String == "Crisps" && row["added_by"] as? String == "Sam")
        #expect(feed.map { $0["action"] as? String } == ["added"] && feed.first?["item_emoji"] as? String == "🥔")

        device.server.clearLog()
        let elsewhere = ClearList(name: "Someone else's", emoji: "🧭")
        elsewhere.isSharedRemotely = true
        elsewhere.sharedAccountScope = UUID().uuidString.lowercased()
        device.context.insert(elsewhere)
        let stray = ListItem(name: "Stray")
        device.context.insert(stray)
        stray.list = elsewhere
        device.engine.itemAdded(stray, in: elsewhere)
        device.engine.itemToggled(stray, in: elsewhere)
        device.engine.itemAssigned(stray, in: elsewhere)
        await device.engine.settle()
        #expect(device.server.log.isEmpty)
    }
}
