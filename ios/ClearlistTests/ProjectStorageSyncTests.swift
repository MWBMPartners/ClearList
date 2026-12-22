//
//  ProjectStorageSyncTests.swift
//  ClearlistTests
//
//  Projects on iOS (ClearList V2 A5; android/docs/API_CONTRACT.md §14): the new fields open an older store, only a list
//  that is or was a project sends the project columns, a server without the migration (PGRST204, PGRST202) breaks
//  nothing and loses nothing, links, what the summary is worked out from, and that nothing picks a project by itself.
//  No network: `TreeServer` (TripTreeEngineTests) stands in.
//

import CoreData
import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

private func answer(_ status: Int, _ json: Any) -> (Data, URLResponse) {
    ((try? JSONSerialization.data(withJSONObject: json)) ?? Data(),
     HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

private let missingColumn: [String: Any] = ["code": "PGRST204",
                                            "message": "Could not find the 'project_type' column of 'grocery_lists' in the schema cache"]

private func remote(_ extra: [String: Any]) throws -> RemoteList {
    var json: [String: Any] = ["id": lower(UUID()), "user_id": lower(UUID()), "name": "Party", "emoji": "🍽️", "list_type": "general",
                               "accent_color_hex": "#5856D6", "updated_at": "2026-12-22T10:00:00+00:00"]
    json.merge(extra) { _, new in new }
    return try JSONDecoder().decode(RemoteList.self, from: JSONSerialization.data(withJSONObject: json))
}

@MainActor private func project(_ name: String = "Party") -> ClearList {
    let list = ClearList(name: name, emoji: "🍽️")
    list.layout = ProjectLayout.project
    list.projectType = ProjectType.dinnerParty.rawValue
    return list
}

private let projectKeys = ["project_type", "project_budget_minor", "project_budget_currency"]

// MARK: - Storage

@MainActor @Suite struct ProjectStorageTests {
    /// A store written before the project fields existed (the same model without them) opens, keeps its list, and the
    /// new fields read as unset.
    @Test func aStoreWithoutTheProjectFieldsOpens() throws {
        let types: [any PersistentModel.Type] = [ClearList.self, ListItem.self, StoreLayout.self, Recipe.self]
        let current = try #require(NSManagedObjectModel.makeManagedObjectModel(for: types))
        // The made model is read only; a copy can be cut back to what V1 had.
        let old = try #require(current.copy() as? NSManagedObjectModel)
        let added = ["projectType", "projectBudgetMinor", "projectBudgetCurrency", "projectLinksData"]
        let entity = try #require(old.entitiesByName["ClearList"])
        #expect(added.allSatisfy { entity.attributesByName[$0] != nil })
        entity.properties.removeAll { added.contains($0.name) }

        let url = FileManager.default.temporaryDirectory.appendingPathComponent("V1-\(UUID().uuidString).store")
        defer { try? FileManager.default.removeItem(at: url) }
        let id = UUID()
        do {
            let coordinator = NSPersistentStoreCoordinator(managedObjectModel: old)
            let store = try coordinator.addPersistentStore(ofType: NSSQLiteStoreType, configurationName: nil, at: url,
                                                           options: [NSPersistentHistoryTrackingKey: true as NSNumber])
            let context = NSManagedObjectContext(concurrencyType: .mainQueueConcurrencyType)
            context.persistentStoreCoordinator = coordinator
            let row = NSEntityDescription.insertNewObject(forEntityName: "ClearList", into: context)
            row.setValue(id, forKey: "id")
            row.setValue("Groceries", forKey: "name")
            row.setValue("🛒", forKey: "emoji")
            try context.save()
            try coordinator.remove(store)
        }

        let schema = Schema(types)
        let container = try ModelContainer(for: schema, configurations: ModelConfiguration(schema: schema, url: url, cloudKitDatabase: .none))
        let lists = try ModelContext(container).fetch(FetchDescriptor<ClearList>())
        let list = try #require(lists.first)
        #expect(lists.count == 1 && list.id == id && list.name == "Groceries")
        #expect(list.projectType == nil && list.projectBudget == nil && list.localProjectLinks.isEmpty && !list.isProject)
        list.layout = ProjectLayout.project
        list.projectBudget = ProjectBudget(minor: 500, currency: "GBP")
        try list.modelContext?.save()
    }

    @Test func theBudgetIsTypedInWholeMinorUnits() {
        let uk = Locale(identifier: "en_GB"), de = Locale(identifier: "de_DE")
        #expect(ProjectEdits.budgetMinor("120", currency: "GBP", locale: uk) == 12_000)
        #expect(ProjectEdits.budgetMinor("19.99", currency: "GBP", locale: uk) == 1_999)
        #expect(ProjectEdits.budgetMinor("19,5", currency: "EUR", locale: de) == 1_950)
        #expect(ProjectEdits.budgetMinor("1500", currency: "JPY", locale: uk) == 1_500)
        for bad in ["", "0", "-4", "lots", "100000000"] { #expect(ProjectEdits.budgetMinor(bad, currency: "GBP", locale: uk) == nil) }
        #expect(ProjectEdits.budgetText(ProjectBudget(minor: 1_999, currency: "GBP"), locale: uk) == "19.99")
    }

    @Test func aPersonalProjectKeepsItsLinksAsIdsOnly() throws {
        let list = project()
        let target = UUID()
        list.localProjectLinks = [LocalProjectLink(role: .shopping, kind: .list, target: target)]
        let stored = try #require(list.projectLinksData.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [[String: Any]] })
        #expect(Set(stored[0].keys) == ["id", "role", "kind", "target"])
        list.localProjectLinks = []
        #expect(list.projectLinksData == nil)
    }

    @Test func anOwnersProjectTurnedIntoSomethingElseCanBeMadeOneAgain() {
        let list = project()
        #expect(!ProjectEdits.canRestore(list, among: [list]))
        list.layout = TripLayout.itinerary
        #expect(list.wasProject && ProjectEdits.canRestore(list, among: [list]))
        let stop = ClearList(name: "Stop")
        stop.parentListID = list.id
        #expect(!ProjectEdits.canRestore(list, among: [list, stop]), "not with stops filed in it")
        list.isSharedRemotely = true
        list.shareRole = "editor"
        #expect(!ProjectEdits.canRestore(list, among: [list]))
        list.shareRole = "owner"
        ProjectEdits.restore(list)
        #expect(list.isProject && !list.wasProject && list.projectKind == .dinnerParty)
    }
}

// MARK: - The wire

@MainActor @Suite struct ProjectWireTests {
    @Test func aListThatIsNoProjectSendsNothingNew() {
        let list = ClearList(name: "Groceries")
        for soleWriter in [false, true] {
            let row = SupabaseRows.list(list, userID: "u", soleWriter: soleWriter)
            #expect(projectKeys.allSatisfy { row[$0] == nil })
        }
        let fields = SyncedListMetadata(list)
        #expect(fields.project == nil)
        #expect(projectKeys.allSatisfy { fields.changes(since: nil)[$0] == nil })
    }

    @Test func aProjectSendsItsTypeAndBudgetPair() {
        let list = project()
        var row = SupabaseRows.list(list, userID: "u")
        #expect(row["project_type"] as? String == "dinner_party" && row["project_budget_minor"] == nil)
        row = SupabaseRows.list(list, userID: "u", soleWriter: true)
        #expect(row["project_budget_minor"] is NSNull && row["project_budget_currency"] is NSNull)
        row = SupabaseRows.list(list, userID: "u", soleWriter: true, backup: true)
        #expect(row["project_budget_minor"] == nil, "a backup never nulls them")

        let before = SyncedListMetadata(list)
        list.projectBudget = ProjectBudget(minor: 5_000, currency: "GBP")
        let added = SyncedListMetadata(list).changes(since: before)
        #expect(Set(added.keys) == ["project_budget_minor", "project_budget_currency"] && added["project_budget_minor"] as? Int == 5_000)
        let withBudget = SyncedListMetadata(list)
        list.projectBudget = nil
        let cleared = SyncedListMetadata(list).changes(since: withBudget)
        #expect(cleared["project_budget_minor"] is NSNull && cleared["project_budget_currency"] is NSNull)

        // A project an older app turned into a plain list still sends what it is.
        list.layout = nil
        #expect(SupabaseRows.list(list, userID: "u")["project_type"] as? String == "dinner_party")
    }

    @Test func aServerThatSaysNothingNeverClearsTheProject() throws {
        let silent = try remote(["layout": "project"])
        #expect(!silent.sendsProjectColumns && SyncedListMetadata(silent).project == nil)
        let migrated = try remote(["layout": "project", "project_type": NSNull(), "project_budget_minor": NSNull(),
                                   "project_budget_currency": NSNull()])
        #expect(migrated.sendsProjectColumns && SyncedListMetadata(migrated).project != nil)

        let list = project()
        list.projectBudget = ProjectBudget(minor: 900, currency: "GBP")
        let local = SyncedListMetadata(list)
        for baseline in [local, nil] {
            let merged = SyncedListMetadata(silent).merging(local: local, baseline: baseline)
            #expect(merged.project == local.project)
        }
    }

    @Test func theTypeAndTheBudgetPairMergeApart() throws {
        let list = project()
        list.projectBudget = ProjectBudget(minor: 900, currency: "GBP")
        let baseline = SyncedListMetadata(list)
        list.projectBudget = ProjectBudget(minor: 1_200, currency: "EUR")
        let theirs = try remote(["layout": "project", "project_type": "meal_plan", "project_budget_minor": 900,
                                 "project_budget_currency": "GBP"])
        let merged = SyncedListMetadata(theirs).merging(local: SyncedListMetadata(list), baseline: baseline)
        #expect(merged.project == SyncedProject(type: "meal_plan", budgetMinor: 1_200, budgetCurrency: "EUR"))
    }

    @Test func linksReadAPrivateOrUnknownStateAsNothingButPrivate() throws {
        let data = try JSONSerialization.data(withJSONObject: ["projectId": lower(UUID()), "canEdit": true, "links": [
            ["id": lower(UUID()), "role": "menu", "state": "secret", "kind": "list", "targetId": lower(UUID()), "name": "Hidden"],
            ["id": lower(UUID()), "role": "nonsense", "state": "open", "kind": "list", "targetId": lower(UUID()), "name": "Shop", "emoji": "🛒"]]])
        let links = try #require(ProjectWire.links(data)).links
        #expect(links[0].state == .private && links[0].name == nil && links[0].targetID == nil && links[0].kind == nil)
        #expect(links[1].role == .other && links[1].name == "Shop")
    }

    @Test func refusalsAreNamed() {
        func refusal(_ status: Int, _ code: String, _ hint: String? = nil) -> ProjectWire.Refusal {
            var body: [String: Any] = ["code": code]
            body["hint"] = hint
            return ProjectWire.refusal(status: status, data: answer(status, body).0)
        }
        #expect(refusal(404, "PGRST202") == .unavailable)
        #expect(refusal(403, "42501", "read_only") == .readOnly)
        #expect(refusal(403, "42501", "target_unavailable") == .targetUnavailable)
        #expect(refusal(403, "42501", "forbidden") == .forbidden)
        #expect(refusal(400, "23514", "too_many") == .tooMany)
        #expect(refusal(400, "23514", "not_linkable") == .notLinkable)
        #expect(refusal(400, "23514", "not_a_project") == .notAProject)
    }
}

// MARK: - The engine and old servers

@MainActor
@Suite(.serialized) final class ProjectSyncTests {
    private let device: TreeDevice
    private nonisolated let scope: String
    private var server: TreeServer { device.server }

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    private func add(_ list: ClearList, shared: Bool) {
        list.backupAccountScope = scope
        if shared {
            list.isSharedRemotely = true
            list.sharedAccountScope = scope
            list.shareRole = "owner"
            list.shareOwnerId = scope
        }
        device.context.insert(list)
    }

    /// PGRST204 on a metadata PATCH: the rest of the edit still goes, and the project stays on the device.
    @Test func anOldServerTakesTheRestOfAnEdit() async throws {
        let list = project()
        add(list, shared: true)
        try await device.start()
        server.intercept = { request in
            guard request.httpMethod == "PATCH", let body = request.httpBody,
                  String(decoding: body, as: UTF8.self).contains("project_") else { return nil }
            return answer(400, missingColumn)
        }
        list.name = "Birthday"
        list.projectBudget = ProjectBudget(minor: 4_000, currency: "GBP")
        device.engine.pushListMetadata(list)
        await device.engine.settle()

        let patches = server.writes.filter { $0.method == "PATCH" }.compactMap { $0.body as? [String: Any] }
        #expect(patches.last?["name"] as? String == "Birthday")
        #expect(patches.last?.keys.contains { $0.hasPrefix("project_") } == false)
        #expect(list.projectBudget?.minor == 4_000 && list.projectType == "dinner_party")
    }

    @Test func aBackupOnAnOldServerDropsOnlyTheProjectColumns() async throws {
        server.intercept = { request in
            guard let body = request.httpBody, String(decoding: body, as: UTF8.self).contains("project_") else { return nil }
            return answer(400, missingColumn)
        }
        let list = project()
        try await device.manager.upsertBackupListRows([SupabaseRows.list(list, userID: scope, soleWriter: true, backup: true)])
        let sent = try #require((server.writes.last?.body as? [[String: Any]])?.first)
        #expect(sent["name"] as? String == "Party" && sent["layout"] as? String == "project" && sent["project_type"] == nil)
        await #expect(throws: SupabaseError.self) {
            try await device.manager.upsertListRows([SupabaseRows.list(list, userID: scope, soleWriter: true)])
        }
    }

    @Test func aServerWithoutTheLinkFunctionsHidesLinks() async throws {
        server.intercept = { request in
            request.url!.path.contains("clearlist_project") ? answer(404, ["code": "PGRST202", "message": "no function"]) : nil
        }
        let list = project()
        add(list, shared: true)
        try await device.start()
        await device.engine.projectLinks.refresh(list.id)
        #expect(device.engine.projectLinks.isUnavailable && device.engine.projectLinks.links.isEmpty)
    }

    /// Personal links stay on the device; once shared the target goes up first, then the link, and the local one goes.
    @Test func sharingUploadsTheTargetThenTheLink() async throws {
        let list = project(), shopping = ClearList(name: "Shop", emoji: "🛒")
        add(list, shared: false)
        add(shopping, shared: false)
        try await device.start()
        let store = device.engine.projectLinks
        try await store.add(list: shopping, role: .shopping, to: list)
        #expect(server.writes.isEmpty && list.localProjectLinks.map(\.target) == [shopping.id])

        server.intercept = { request in
            request.url!.path.contains("clearlist_project") ? answer(200, ["projectId": "", "canEdit": true, "links": []]) : nil
        }
        list.isSharedRemotely = true
        list.sharedAccountScope = scope
        list.shareRole = "owner"
        await store.uploadPending(list)

        let paths = server.writes.map(\.path)
        let row = try #require(paths.firstIndex(of: "/rest/v1/grocery_lists"))
        let link = try #require(paths.firstIndex(of: ProjectWire.addPath))
        #expect(row < link)
        #expect((server.writes[link].body as? [String: Any])?["p_list"] as? String == lower(shopping.id))
        #expect(list.localProjectLinks.isEmpty && !shopping.isSharedRemotely, "an upload shares nothing")
    }

    /// The target may not have come from iCloud yet: its link waits, and nothing is asked of the server.
    @Test func aLinkWhoseTargetIsNotHereYetIsKept() async throws {
        let list = project()
        add(list, shared: true)
        list.localProjectLinks = [LocalProjectLink(role: .shopping, kind: .list, target: UUID())]
        try await device.start()
        await device.engine.projectLinks.uploadPending(list)
        #expect(list.localProjectLinks.count == 1)
        #expect(!server.writes.contains { $0.path == ProjectWire.addPath })
    }

    /// Stopping from the share sheet, without the project page having been opened, keeps the links under their own ids,
    /// and a personal project's link to a list that takes a new id follows it.
    @Test func stopSharingKeepsTheLinksAndFollowsNewIDs() async throws {
        let list = project(), shopping = ClearList(name: "Shop"), other = project("Picnic")
        add(list, shared: true)
        add(shopping, shared: false)
        add(other, shared: false)
        other.localProjectLinks = [LocalProjectLink(role: .other, kind: .list, target: shopping.id)]
        try await device.start()
        let link = UUID(), target = shopping.id
        server.intercept = { request in
            if request.url!.path == ProjectWire.linksPath {
                return answer(200, ["projectId": "", "canEdit": true, "links": [
                    ["id": lower(link), "role": "shopping", "state": "open", "kind": "list", "targetId": lower(target), "name": "Shop", "emoji": "🛒"],
                    ["id": lower(UUID()), "role": "other", "state": "private"]]])
            }
            return request.httpMethod == "DELETE" ? answer(200, [Any]()) : nil
        }
        try await device.engine.stopSharing(list)
        #expect(!list.isSharedRemotely)
        #expect(list.localProjectLinks == [LocalProjectLink(id: link, role: .shopping, kind: .list, target: target)])

        TripTreeEdits.reidentify([shopping])
        #expect(shopping.id != target)
        #expect(list.localProjectLinks.map(\.target) == [shopping.id] && other.localProjectLinks.map(\.target) == [shopping.id])
    }

    @Test func aProjectWhoseLinksCannotBeReadStaysShared() async throws {
        let list = project()
        add(list, shared: true)
        try await device.start()
        server.intercept = { request in request.url!.path == ProjectWire.linksPath ? answer(503, [String: Any]()) : nil }
        await #expect(throws: SharedListError.self) { try await device.engine.stopSharing(list) }
        #expect(list.isSharedRemotely)
    }

    @Test func aLinkThatCannotBeAddedOfflineIsNotQueued() async throws {
        let list = project(), shopping = ClearList(name: "Shop")
        add(list, shared: true)
        add(shopping, shared: true)
        try await device.start()
        server.offline = true
        await #expect(throws: (any Error).self) { try await device.engine.projectLinks.add(list: shopping, role: .shopping, to: list) }
        #expect(list.localProjectLinks.isEmpty)
    }

    /// Losing access (here: the owner deleted it) clears the links the device kept.
    @Test func removalOfAccessClearsTheLinks() async throws {
        let owner = UUID().uuidString.lowercased()
        let list = project()
        add(list, shared: true)
        list.shareRole = "editor"
        list.shareOwnerId = owner
        list.localProjectLinks = [LocalProjectLink(role: .other, kind: .recipe, target: UUID())]
        server.put(list.id, name: "Party", parent: nil, root: nil, owner: owner, deleted: true, layout: "project")
        try await device.start()
        device.engine.subscribe(to: list)
        await device.engine.settle()
        device.receiveList(list.id, on: list.id, kind: .update)
        await device.engine.settle()
        #expect(list.shareRole == "revoked" && list.projectLinksData == nil)
    }
}

// MARK: - The summary's inputs, and what is never picked

@MainActor @Suite struct ProjectChoiceTests {
    @Test func tasksAndCostsAreReadFromTheList() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let list = project()
        context.insert(list)
        let mine = ListItem(name: "Cook"), priced = ListItem(name: "Wine"), costed = ListItem(name: "Cake")
        mine.assignedTo = "Xav"
        priced.estimatedPrice = 9.5
        costed.costMinor = 2_000
        costed.currency = "GBP"
        for item in [mine, priced, costed] { context.insert(item); item.list = list }
        let me = AssignablePerson(name: "Xav", userID: nil, colorHex: "#000000", isMe: true)
        let tasks = ProjectFacts.tasks(of: list, people: [me], me: nil)
        #expect(tasks.first { $0.id == lower(mine.id) }?.assigneeID == "me", "a household 'me' is me")
        let costs = ProjectFacts.costs(lists: [list]) { _ in [] }
        #expect(costs.count == 2)
        #expect(costs.first { $0.id == lower(costed.id) }?.minor == 2_000)
        #expect(costs.first { $0.id == lower(priced.id) }?.minor == nil, "a price without a currency is unknown")
    }

    @Test func nothingPicksAProjectByItself() {
        let party = project(), other = ClearList(name: "Ideas")
        #expect(CompanionInboxApplier.primaryWritableList(in: [party, other], preferredID: "")?.id == other.id)
        #expect(CompanionInboxApplier.primaryWritableList(in: [party], preferredID: "") == nil)

        func snapshot(_ id: String, pinned: Bool, isProject: Bool?) -> WidgetListSnapshot {
            var snapshot = WidgetListSnapshot(id: id, name: id, emoji: "📝", accentColorHex: "#000000", isPinned: pinned, items: [])
            snapshot.isProject = isProject
            return snapshot
        }
        let lists = [snapshot("p", pinned: true, isProject: true), snapshot("l", pinned: false, isProject: nil)]
        #expect(WidgetListSnapshot.primary(in: lists, groceryID: nil)?.id == "l")
        #expect(WidgetListSnapshot.primary(in: [lists[0]], groceryID: nil) == nil)
        #expect(WidgetListSnapshot.primary(in: lists, groceryID: "p")?.id == "p", "one the person set is theirs")

        let summaries = [ListSummary(id: "p", name: "P", emoji: "", accentColorHex: "", isProject: true),
                         ListSummary(id: "l", name: "L", emoji: "", accentColorHex: "")]
        #expect(ListSummary.defaultDestinationID(in: summaries, groceryID: nil) == "l")
    }

    @Test func aFinishedProjectIsNeverTidiedAway() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let list = project()
        list.isPermanent = true
        context.insert(list)
        let item = ListItem(name: "Cook")
        context.insert(item)
        item.list = list
        item.isChecked = true
        item.checkedAt = .distantPast
        #expect(PermanentListCycle.archiveEndedTrip(list, in: context) == 0 && list.items.count == 1)
    }

    @Test func onlyDinnerPartyAndMealPlanSuggestTasks() {
        #expect(ProjectType.general.suggestedTasks.isEmpty && ProjectType.trip.suggestedTasks.isEmpty)
        #expect(!ProjectType.dinnerParty.suggestedTasks.isEmpty && !ProjectType.mealPlan.suggestedTasks.isEmpty)
    }
}
