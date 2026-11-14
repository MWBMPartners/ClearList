//
//  TripTreeTests.swift
//  ClearlistTests
//
//  The trip tree on this device (holiday plan M5, docs/plans/designs/M5-trips.md §1.1-1.3, §9.1): ordering,
//  depth and roots derived from plain ids, the edits that shape a tree (each refusing what the server would),
//  plans moving between stops, orphans, and copies keeping plan fields. Android: `core/features-logic`
//  `TripTreeTest`, `core/data` `TripRepositoryTest`. `newStopsAreFiledAndInheritTheTripsSharing` is in
//  TripSyncTests (§4.11); Home's and the Archive's filters are the trip screens' (UI).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
    return (container, ModelContext(container))
}

@MainActor private func trip(_ name: String = "Italy") -> ClearList {
    let list = ClearList(name: name, emoji: "🧭", accentColorHex: "#2DD4BF")
    list.layout = TripLayout.itinerary
    list.backupAccountScope = "acct"
    return list
}

@MainActor private func stop(_ name: String, under parent: ClearList, order: Int? = nil, start: Date? = nil) -> ClearList {
    let list = ClearList(name: name)
    list.layout = TripLayout.itinerary
    list.parentListID = parent.id
    list.rootListID = parent.treeRootID
    list.sortOrderInParent = order
    list.eventDate = start
    list.fileUnderTrip()
    TripTreeEdits.inheritSharing(list, from: parent)
    return list
}

private let rome = Place(name: "Rome", latitude: 41.893, longitude: 12.483, timeZoneID: "Europe/Rome")
private let tokyo = Place(name: "Tokyo", latitude: 35.6762, longitude: 139.6503, timeZoneID: "Asia/Tokyo")

@MainActor
@Suite struct TripTreeTests {
    @Test func childrenSortByOrderThenDateThenID() {
        let root = trip()
        let june1 = Date(timeIntervalSince1970: 1_780_308_000), june5 = Date(timeIntervalSince1970: 1_780_653_600)
        let late = stop("Late", under: root, order: 2)
        let early = stop("Early", under: root, order: 0)
        let datedLater = stop("Dated later", under: root, order: 1, start: june5)
        let datedSooner = stop("Dated sooner", under: root, order: 1, start: june1)
        let undated = stop("Undated", under: root, order: 1)
        let unordered = stop("Unordered", under: root)                       // nil reads as 0
        let tieA = stop("Tie A", under: root, order: 3), tieB = stop("Tie B", under: root, order: 3)
        let (first, second) = tieA.id.uuidString < tieB.id.uuidString ? (tieA, tieB) : (tieB, tieA)
        let lists = [late, tieB, early, datedLater, undated, datedSooner, unordered, tieA, root]
        let order = TripTree.children(of: root.id, in: lists).map(\.id)
        #expect(order.count == 8)
        let firstTwo = Set(order.prefix(2))
        #expect(firstTwo == [early.id, unordered.id])
        #expect(Array(order[2...4]) == [datedSooner.id, datedLater.id, undated.id])
        #expect(Array(order[5...]) == [late.id, first.id, second.id])
        // A CloudKit duplicate (one id twice) is listed once.
        #expect(TripTree.children(of: root.id, in: lists + [late]).count == 8)
    }

    @Test func depthAndTreeAreDerivedFromIDs() {
        let root = trip(), s1 = stop("S1", under: root, order: 0), s2 = stop("S2", under: root, order: 1)
        let t1 = stop("T1", under: s1)
        let lists = [t1, s2, root, s1]
        #expect(TripTree.depth(of: root, in: lists) == 1 && TripTree.depth(of: s1, in: lists) == 2)
        #expect(TripTree.depth(of: t1, in: lists) == 3)
        #expect(TripTree.depth(of: t1, in: [t1]) == 2)                       // a missing parent counts as a root above
        #expect(TripTree.tree(rootID: root.id, in: lists).map(\.id) == [root.id, s1.id, s2.id, t1.id])
        #expect(TripTree.descendants(of: s1.id, in: lists).map(\.id) == [t1.id])
        #expect(TripTree.root(of: t1, in: lists) === root && TripTree.root(of: root, in: lists) === root)
        #expect(t1.treeRootID == root.id && root.treeRootID == root.id)
        #expect(root.isItinerary && root.isTripNode && !root.isStop && t1.isStop)
        #expect(TripTree.canAddChild(to: s1, in: lists) && !TripTree.canAddChild(to: t1, in: lists))
        #expect(!TripTree.canAddChild(to: ClearList(name: "Plain"), in: lists))
    }

    @Test func onlyTheOwnerShapesATree() {
        let root = trip()
        root.isSharedRemotely = true
        root.shareRole = "editor"
        let s1 = stop("S1", under: root, order: 0), s2 = stop("S2", under: root, order: 1)
        let lists = [root, s1, s2]
        #expect(!root.canShapeTree && !s1.canShapeTree)
        #expect(!TripTreeEdits.makeTrip(ClearList(name: "x").sharedAsEditor()))
        #expect(!TripTreeEdits.turnBackIntoList(root, in: [root]))
        #expect(!TripTreeEdits.reorder([s2, s1]) && s1.sortOrderInParent == 0)
        #expect(!TripTreeEdits.moveOutOfTrip(s1, lists: lists) && s1.parentListID == root.id)
        root.shareRole = "owner"; s1.shareRole = "owner"; s2.shareRole = "owner"
        #expect(TripTreeEdits.reorder([s2, s1]) && s2.sortOrderInParent == 0 && s1.sortOrderInParent == 1)
        #expect(TripTreeEdits.move(s1, up: true, in: lists) && s1.sortOrderInParent == 0 && s2.sortOrderInParent == 1)
        #expect(!TripTreeEdits.move(s1, up: true, in: lists))                // already first
    }

    @Test func turningBackIntoAListNeedsNoStops() {
        let root = trip(), s1 = stop("S1", under: root)
        #expect(!TripTreeEdits.turnBackIntoList(root, in: [root, s1]) && root.isItinerary)
        #expect(!TripTreeEdits.turnBackIntoList(s1, in: [root, s1]))        // a stop is always an itinerary
        #expect(TripTreeEdits.turnBackIntoList(root, in: [root]) && root.layout == nil && !root.isTripNode)
        #expect(TripTreeEdits.makeTrip(root) && root.isItinerary)
        let template = ClearList(name: "Packing")
        template.isTemplate = true
        #expect(!TripTreeEdits.makeTrip(template) && template.layout == nil)
    }

    @Test func movingInNeedsAPersonalChildlessListOfTheSameOwner() {
        let root = trip(), s1 = stop("S1", under: root, order: 3)
        let list = ClearList(name: "Rome sights")
        list.backupAccountScope = "acct"
        var lists = [root, s1, list]
        #expect(TripTreeEdits.moveIntoTrip(list, under: s1, lists: lists))
        #expect(list.parentListID == s1.id && list.rootListID == root.id && list.sortOrderInParent == 0)
        #expect(list.layout == "itinerary" && list.isArchived && list.archiveReason == "In a trip")

        let shared = ClearList(name: "Shared")
        shared.isSharedRemotely = true
        shared.shareRole = "owner"
        let parentWithChild = ClearList(name: "Has a stop")
        let child = stop("Child", under: parentWithChild)
        parentWithChild.layout = nil
        let template = ClearList(name: "Template")
        template.isTemplate = true
        lists += [shared, parentWithChild, child, template]
        #expect(!TripTreeEdits.moveIntoTrip(shared, under: root, lists: lists))
        #expect(!TripTreeEdits.moveIntoTrip(parentWithChild, under: root, lists: lists))
        #expect(!TripTreeEdits.moveIntoTrip(template, under: root, lists: lists))
        #expect(!TripTreeEdits.moveIntoTrip(root, under: s1, lists: lists))                   // into itself
        #expect(!TripTreeEdits.moveIntoTrip(ClearList(name: "Under a plain list"), under: ClearList(name: "Plain"), lists: lists))
        #expect(!TripTreeEdits.moveIntoTrip(ClearList(name: "Too deep"), under: list, lists: lists))    // a 4th level

        // A shared trip takes only a list of its own account, which joins its sharing.
        let sharedTrip = trip("Shared trip")
        sharedTrip.isSharedRemotely = true
        sharedTrip.sharedAccountScope = "acct"
        sharedTrip.shareRole = "owner"
        sharedTrip.shareOwnerId = "me"
        let otherAccount = ClearList(name: "Other account's")
        otherAccount.backupAccountScope = "other"
        #expect(!TripTreeEdits.moveIntoTrip(otherAccount, under: sharedTrip, lists: [sharedTrip, otherAccount]))
        let mine = ClearList(name: "Mine")
        mine.backupAccountScope = "acct"
        #expect(TripTreeEdits.moveIntoTrip(mine, under: sharedTrip, lists: [sharedTrip, mine]))
        #expect(mine.isSharedRemotely && mine.sharedAccountScope == "acct" && mine.shareRole == "owner" && mine.shareOwnerId == "me")
    }

    @Test func movingOutUnfilesTheList() {
        let root = trip(), s1 = stop("S1", under: root, order: 2), t1 = stop("T1", under: s1)
        #expect(!TripTreeEdits.moveOutOfTrip(s1, lists: [root, s1, t1]))     // leaves only
        #expect(TripTreeEdits.moveOutOfTrip(t1, lists: [root, s1, t1]))
        #expect(t1.parentListID == nil && t1.rootListID == nil && t1.sortOrderInParent == nil)
        #expect(!t1.isArchived && t1.archiveReason == nil && !t1.isStop)
        #expect(TripTreeEdits.moveOutOfTrip(s1, lists: [root, s1, t1]) && !s1.isArchived)
        #expect(!TripTreeEdits.moveOutOfTrip(root, lists: [root]))
    }

    @Test func reidentifyRewritesParentsAndRoots() {
        let root = trip(), s1 = stop("S1", under: root), t1 = stop("T1", under: s1)
        let outside = UUID()
        let loose = stop("Loose", under: trip("Elsewhere"))
        loose.parentListID = outside
        let old = [root.id, s1.id, t1.id]
        let map = TripTreeEdits.reidentify([root, s1, t1, loose])
        #expect(old.compactMap { map[$0] } == [root.id, s1.id, t1.id])
        #expect(s1.parentListID == root.id && t1.parentListID == s1.id && t1.rootListID == root.id)
        #expect(loose.parentListID == outside)                               // ids outside the map are kept
    }

    @Test func movingAPlanCopiesEveryFieldAndDeletesTheOriginal() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip()
        let romeStop = stop("Rome", under: root, order: 0), tokyoStop = stop("Tokyo", under: root, order: 1)
        romeStop.eventPlace = "Rome"; romeStop.place = rome
        tokyoStop.eventPlace = "Tokyo"; tokyoStop.place = tokyo
        for list in [root, romeStop, tokyoStop] { context.insert(list) }
        let plan = ListItem(name: "Museum", notes: "Book ahead", estimatedPrice: 12, sortOrder: 0)
        context.insert(plan)
        plan.list = romeStop
        plan.dayDate = "2026-06-02"
        plan.startAt = SupabaseTimestamp.parse("2026-06-02T08:30:00Z")      // 10:30 in Rome
        plan.endAt = SupabaseTimestamp.parse("2026-06-02T10:00:00Z")
        plan.place = Place(name: "Vatican Museums", latitude: 41.9065, longitude: 12.4536, timeZoneID: "Europe/Rome")
        plan.bookingRef = "VAT-77"
        plan.costMinor = 2_000
        plan.currency = "EUR"
        plan.travelModeToNext = "walk"
        plan.link = "https://www.museivaticani.va"
        plan.assignedTo = "Sam"
        plan.setCrossedOut(true, by: "Sam", at: Date(timeIntervalSince1970: 1_780_000_000))
        let existing = ListItem(name: "Sushi", sortOrder: 4)
        context.insert(existing)
        existing.list = tokyoStop
        let originalID = plan.id
        var added: [UUID] = [], deleted: [UUID] = []

        let moved = TripTreeEdits.movePlan(plan, to: tokyoStop, day: "2026-06-05", lists: [root, romeStop, tokyoStop], in: context,
                                           added: { item, list in added.append(item.id); #expect(list === tokyoStop) },
                                           beforeDelete: { deleted.append($0.id) })
        try context.save()
        #expect(moved.id != originalID && moved.list === tokyoStop && moved.sortOrder == 5)
        #expect(moved.dayDate == "2026-06-05")
        // 10:30 local time kept, now in Tokyo (UTC+9), and the end moves with it.
        #expect(moved.startAt == SupabaseTimestamp.parse("2026-06-05T01:30:00Z"))
        #expect(moved.endAt == SupabaseTimestamp.parse("2026-06-05T03:00:00Z"))
        #expect(moved.place?.name == "Vatican Museums" && moved.bookingRef == "VAT-77")
        #expect(moved.costMinor == 2_000 && moved.currency == "EUR" && moved.travelModeToNext == "walk")
        #expect(moved.notes == "Book ahead" && moved.estimatedPrice == 12 && moved.link == "https://www.museivaticani.va")
        #expect(moved.assignedTo == "Sam" && moved.crossedOutBy == "Sam" && moved.crossedOutAt != nil)
        #expect(added == [moved.id] && deleted == [originalID])
        #expect(try context.fetch(FetchDescriptor<ListItem>()).allSatisfy { $0.id != originalID })
        #expect(!romeStop.items.contains { $0.id == originalID })

        // To Ideas: the day goes, the times stay.
        let ideas = TripTreeEdits.movePlan(moved, to: romeStop, day: nil, lists: [root, romeStop, tokyoStop], in: context)
        #expect(ideas.dayDate == nil && ideas.startAt == SupabaseTimestamp.parse("2026-06-05T01:30:00Z"))
    }

    @Test func orphansAreStopsWhoseTripIsMissing() {
        let root = trip(), s1 = stop("S1", under: root), t1 = stop("T1", under: s1)
        let gone = trip("Gone"), orphan = stop("Orphan", under: gone)
        let half = stop("Half", under: root)
        half.parentListID = UUID()                                           // parent missing, root here
        let lists = [root, s1, t1, orphan, half]
        #expect(Set(TripTree.orphans(in: lists).map(\.id)) == [orphan.id, half.id])
        #expect(TripTree.orphans(in: [root, s1, t1]).isEmpty)
        #expect(Set(TripTree.orphans(in: [s1, t1]).map(\.id)) == [s1.id, t1.id])   // the trip hasn't arrived yet
    }

    @Test func copiesKeepPlanFields() {
        let plan = ListItem(name: "Train")
        plan.startAt = Date(timeIntervalSince1970: 1_780_389_000)
        plan.endAt = Date(timeIntervalSince1970: 1_780_396_200)
        plan.durationMinutes = nil
        plan.dayDate = "2026-06-02"
        plan.place = rome
        plan.bookingRef = "PNR"
        plan.costMinor = 4_500
        plan.currency = "EUR"
        plan.travelModeToNext = "transit"
        let copy = ListTemplates.copy(of: plan)
        #expect(SyncedItemFields(copy).startAt == SyncedItemFields(plan).startAt)
        #expect(copy.endAt == plan.endAt && copy.dayDate == "2026-06-02" && copy.place == rome)
        #expect(copy.bookingRef == "PNR" && copy.costMinor == 4_500 && copy.currency == "EUR" && copy.travelModeToNext == "transit")
        // A plain item's copy has none.
        let plain = ListTemplates.copy(of: ListItem(name: "Milk"))
        #expect(plain.startAt == nil && plain.place == nil && plain.costMinor == nil)
    }

    @Test func placeAccessorOnItemsWritesOnlyWhatChanges() throws {
        let (container, context) = try makeContext()
        _ = container
        let item = ListItem(name: "Lunch")
        context.insert(item)
        #expect(item.place == nil)
        item.placeName = "Half"
        #expect(item.place == nil)                                           // a name alone isn't a place
        item.place = rome
        #expect(item.place == rome && item.placeName == "Rome" && item.placeTimeZoneID == "Europe/Rome")
        item.place = Place(name: "Rome", latitude: 41.893, longitude: 12.483)
        #expect(item.placeTimeZoneID == nil && item.placeLatitude == 41.893)
        item.place = nil
        #expect(item.placeName == nil && item.placeLatitude == nil && item.placeLongitude == nil)
        // A plan is an item of a trip node; its end falls back to start + duration, then the start.
        let list = trip()
        context.insert(list)
        item.list = list
        #expect(item.isPlan && item.planEnd == nil)
        item.startAt = Date(timeIntervalSince1970: 1_000)
        #expect(item.planEnd == Date(timeIntervalSince1970: 1_000))
        item.durationMinutes = 30
        #expect(item.planEnd == Date(timeIntervalSince1970: 2_800))
        item.endAt = Date(timeIntervalSince1970: 5_000)
        #expect(item.planEnd == Date(timeIntervalSince1970: 5_000))
    }

    @Test func makingATripStoresItsDatesAtNoon() {
        // An event at 23:30 London on 1 June (00:30 in Rome, on the 2nd), ending 08:00 on 3 June.
        let list = ClearList(name: "Italy")
        list.eventDate = SupabaseTimestamp.parse("2026-06-01T22:30:00Z")
        list.eventEndDate = SupabaseTimestamp.parse("2026-06-03T07:00:00Z")
        list.place = rome
        list.eventPlace = rome.name
        #expect(TripTreeEdits.makeTrip(list))
        #expect(list.eventDate == SupabaseTimestamp.parse("2026-06-02T10:00:00Z"))
        #expect(list.eventEndDate == SupabaseTimestamp.parse("2026-06-03T10:00:00Z"))
        #expect(TripTree.days(of: list, in: [list]) == ["2026-06-02", "2026-06-03"])
        // Already at noon: nothing changes; without dates, none are made.
        let again = list.eventDate
        #expect(TripTreeEdits.makeTrip(list) && list.eventDate == again)
        let undated = ClearList(name: "Someday")
        #expect(TripTreeEdits.makeTrip(undated) && undated.eventDate == nil && undated.eventEndDate == nil)
    }

    @Test func zonesReadTheStoredPlaceAndInheritFromParents() {
        let root = trip()
        root.place = tokyo
        root.eventPlace = tokyo.name
        let romeStop = stop("Rome", under: root)
        romeStop.place = rome
        romeStop.eventPlace = rome.name
        let sub = stop("Trastevere", under: romeStop)
        let lists = [root, romeStop, sub]
        #expect(TripTree.zone(of: sub, in: lists).identifier == "Europe/Rome")       // inherited
        #expect(TripTree.ownZone(of: sub) == nil && TripTree.ownZone(of: romeStop)?.identifier == "Europe/Rome")
        // An older build edits the place's text: the stored place (and its zone) is kept, so the stop's days and
        // times don't move under it.
        romeStop.eventPlace = "Roma"
        #expect(romeStop.effectivePlace == nil)
        #expect(TripTree.zone(of: romeStop, in: lists).identifier == "Europe/Rome")
        // Without any place: the parent's, then the device's.
        romeStop.place = nil
        #expect(TripTree.zone(of: sub, in: lists).identifier == "Asia/Tokyo")
        #expect(TripTree.zone(of: trip(), in: []) == .autoupdatingCurrent) // M9b: follows system zone changes
    }

    @Test func everydayListsSkipStops() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(), s1 = stop("Rome", under: root)
        context.insert(root)
        context.insert(s1)
        #expect(root.isEverydayList && !s1.isEverydayList)
        // An older iPhone restored the stop from its Archive: still a stop, still not an everyday list.
        s1.isArchived = false
        s1.archiveReason = nil
        #expect(!s1.isEverydayList)
        let archived = ClearList(name: "Old")
        archived.isArchived = true
        #expect(!archived.isEverydayList)
        // Due-date reminders follow it.
        let item = ListItem(name: "Colosseum")
        context.insert(item)
        item.dueDate = Date(timeIntervalSinceNow: 3_600)
        item.list = s1
        #expect(!NotificationService.remindsHere(item, myUserID: nil))
        item.list = root
        #expect(NotificationService.remindsHere(item, myUserID: nil))
    }
}

private extension ClearList {
    func sharedAsEditor() -> ClearList {
        isSharedRemotely = true
        shareRole = "editor"
        return self
    }
}
