//
//  TripHubStorageTests.swift
//  ClearlistTests
//
//  What the trip hub stores (V2 phase 7; docs/clearlist-v2/ARCHITECTURE.md A11, android/docs/API_CONTRACT.md §18): rows
//  and patches without its fields are V1's, its fields sync and clear, a row that doesn't name one leaves it, and the
//  writers save what was accepted and nothing else. Android: `TripHubSyncTest`, `TripHubRepositoryTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let listColumns: Set = ["travellers", "stay_draft", "project_budget_minor", "project_budget_currency"]
private let rome = Place(name: "Rome", latitude: 41.893, longitude: 12.483, timeZoneID: "Europe/Rome")

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
    return (container, ModelContext(container))
}

private func epoch(_ day: String, _ minute: Int, _ zone: String = "Europe/Rome") -> Int {
    TripTime.epoch(TripTime.instant(day: day, minute: minute, zone: TimeZone(identifier: zone)!)!)
}
private func date(_ day: String, _ minute: Int = 720) -> Date { Date(timeIntervalSince1970: TimeInterval(epoch(day, minute))) }

@MainActor private func trip(_ context: ModelContext? = nil, first: String = "2027-05-01", last: String = "2027-05-06") -> ClearList {
    let list = ClearList(name: "Italy", emoji: "🧭", accentColorHex: "#2DD4BF")
    list.layout = TripLayout.itinerary
    list.backupAccountScope = "acct"
    list.eventPlace = rome.name
    list.place = rome
    list.eventDate = date(first)
    list.eventEndDate = date(last)
    context?.insert(list)
    return list
}

@MainActor private func plan(_ name: String, on day: String?, in list: ClearList, _ edit: (ListItem) -> Void = { _ in }) -> ListItem {
    let item = ListItem(name: name, sortOrder: list.items.count)
    item.dayDate = day
    edit(item)
    list.items.append(item)
    return item
}

private func remote(_ row: [String: Any], leavingOut left: Set<String> = []) throws -> RemoteList {
    var full: [String: Any] = ["user_id": "u", "updated_at": "2026-12-28T10:00:00Z"]
    for column in listColumns { full[column] = NSNull() }
    full.merge(row) { _, new in new }
    for column in left { full[column] = nil }
    return try JSONDecoder().decode(RemoteList.self, from: JSONSerialization.data(withJSONObject: full))
}

@MainActor
@Suite struct TripHubSyncTests {
    private let listID = UUID()
    private let deadline = "2027-04-20 18:00 Europe/Rome assumed"

    @Test func withoutItsFieldsEveryRowAndPatchIsV1s() {
        let item = ListItem(name: "Milk")
        for sole in [false, true] {
            #expect(SupabaseRows.item(item, listID: listID, userID: "u", soleWriter: sole)["cancel_by"] == nil)
        }
        for list in [trip(), ClearList(name: "Shop")] {
            for sole in [false, true] {
                #expect(listColumns.isDisjoint(with: SupabaseRows.list(list, userID: "u", soleWriter: sole).keys))
            }
            let base = SyncedListMetadata(list)
            list.name = "Renamed"
            #expect(Set(SyncedListMetadata(list).changes(since: base).keys) == ["name"])
            // Taking away what it never had marks nothing.
            list.tripTravellers = nil
            list.tripBudget = nil
            #expect(list.travellers == nil && list.projectBudgetMinor == nil)
        }
        // Only a trip has them: a plain list that was one sends none.
        let plain = ClearList(name: "Was a trip")
        plain.travellers = 2
        #expect(SupabaseRows.list(plain, userID: "u")["travellers"] == nil)
    }

    @Test func aCancelByDateIsSentWholeClearedAndKeptWhenUnreadable() throws {
        let item = ListItem(name: "Hotel")
        let base = SyncedItemFields(item)
        item.cancelBy = StoredCancelBy(deadline)
        let patch = SyncedItemFields(item).changes(since: base)
        #expect(patch.count == 1 && patch["cancel_by"] as? String == deadline)
        // What the confirmation said never leaves the device.
        item.bookingSaid = BookingSaid(facts: BookingFacts(type: "hotel", place: "Rome"), sentAt: 5)
        let row = SupabaseRows.item(item, listID: listID, userID: "u", soleWriter: true)
        #expect(row["cancel_by"] as? String == deadline && !row.values.contains { ($0 as? String)?.contains("facts") == true })
        // A zone this device doesn't know: kept as it came, and shown as none.
        var server = row
        server["updated_at"] = "2026-12-28T10:00:00Z"
        server["cancel_by"] = "2027-04-20 18:00 Mars/Olympus"
        let received = try JSONDecoder().decode(RemoteListItem.self, from: JSONSerialization.data(withJSONObject: server))
        SyncedItemFields(received, fallback: item).apply(to: item)
        #expect(item.cancelByText == "2027-04-20 18:00 Mars/Olympus" && item.cancelBy == nil && item.bookingSaid?.sentAt == 5)
        // Taken away: a null for the PATCH, and on the owner's own row.
        let sent = SyncedItemFields(item)
        item.cancelByText = ""
        #expect(SyncedItemFields(item).changes(since: sent)["cancel_by"] is NSNull)
        #expect(SupabaseRows.item(item, listID: listID, userID: "u", soleWriter: true)["cancel_by"] is NSNull)
        #expect(SupabaseRows.item(item, listID: listID, userID: "u")["cancel_by"] == nil)
        // Not the server's shape: never sent.
        for bad in ["soon", "2027-04-20", "2027-04-20 18:00 Europe/Rome\n", "2027-04-20 18:00 Europe/Rome guessed"] {
            #expect(ServerBounds.cancelBy(bad) == nil)
        }
        // A copy keeps both, as it keeps the reference.
        item.cancelByText = deadline
        let copy = ListTemplates.copy(of: item)
        #expect(copy.cancelByText == deadline && copy.bookingSaid == item.bookingSaid)
    }

    @Test func twoPeoplesEditsMergeFieldByField() throws {
        let list = trip()
        list.tripTravellers = 2
        list.tripBudget = TripHubMoney(minor: 100_000, currency: "EUR")
        list.stayDraftJSON = #"{"v":1,"id":"a"}"#
        var journal = ListMetadataJournal()
        let server = SupabaseRows.list(list, userID: "u")
        #expect(listColumns.isSubset(of: server.keys))
        _ = journal.receive(SyncedListMetadata(try remote(server)), local: SyncedListMetadata(list), listID: list.id)
        // Here: three travellers. There: another budget and draft.
        list.tripTravellers = 3
        var theirs = server
        theirs["project_budget_minor"] = 90_000
        theirs["project_budget_currency"] = "GBP"
        theirs["stay_draft"] = #"{"v":1,"id":"b"}"#
        journal.receive(SyncedListMetadata(try remote(theirs)), local: SyncedListMetadata(list), listID: list.id).apply(to: list)
        #expect(list.tripTravellers == 3 && list.tripBudget == TripHubMoney(minor: 90_000, currency: "GBP"))
        #expect(list.stayDraftJSON == #"{"v":1,"id":"b"}"#)
        let entry = try #require(journal.pending[list.id.uuidString])
        let patch = entry.fields.changes(since: entry.baseline)
        #expect(patch.count == 1 && patch["travellers"] as? Int == 3)
        // Someone takes the budget away: it goes here too.
        theirs["travellers"] = 3
        theirs["project_budget_minor"] = NSNull()
        theirs["project_budget_currency"] = NSNull()
        journal.receive(SyncedListMetadata(try remote(theirs)), local: SyncedListMetadata(list), listID: list.id).apply(to: list)
        #expect(list.tripBudget == nil && journal.pending.isEmpty)
    }

    @Test func aRowThatDoesntNameAFieldLeavesIt() throws {
        let list = trip()
        list.tripTravellers = 2
        list.stayDraftJSON = "draft"
        var journal = ListMetadataJournal()
        let row = SupabaseRows.list(list, userID: "u")
        _ = journal.receive(SyncedListMetadata(try remote(row)), local: SyncedListMetadata(list), listID: list.id)
        // Realtime leaves out a long draft that didn't change.
        var renamed = row
        renamed["name"] = "Rome"
        journal.receive(SyncedListMetadata(try remote(renamed, leavingOut: ["stay_draft"])), local: SyncedListMetadata(list), listID: list.id).apply(to: list)
        #expect(list.name == "Rome" && list.stayDraftJSON == "draft" && journal.pending.isEmpty)
        #expect(journal.acknowledged[list.id.uuidString]?.trip?.stayDraft == "draft")
        // A server without the columns.
        journal.receive(SyncedListMetadata(try remote(renamed, leavingOut: listColumns)), local: SyncedListMetadata(list), listID: list.id).apply(to: list)
        #expect(list.tripTravellers == 2 && list.stayDraftJSON == "draft")
        // A journal from before them.
        var old = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(SyncedListMetadata(list))) as? [String: Any])
        old["trip"] = nil
        #expect(try JSONDecoder().decode(SyncedListMetadata.self, from: JSONSerialization.data(withJSONObject: old)).trip == nil)
    }

    @Test func clearedFieldsAreClearedOnTheOwnersOwnRow() {
        let list = trip()
        list.tripTravellers = 2
        list.tripBudget = TripHubMoney(minor: 5, currency: "EUR")
        list.stayDraftJSON = "draft"
        let base = SyncedListMetadata(list)
        list.tripTravellers = nil
        list.tripBudget = nil
        list.stayDraftJSON = ""
        for row in [SupabaseRows.list(list, userID: "u", soleWriter: true, backup: true), SyncedListMetadata(list).changes(since: base)] {
            #expect(listColumns.allSatisfy { row[$0] is NSNull })
        }
        // A shared list's full row can land on another member's: no nulls.
        #expect(listColumns.isDisjoint(with: SupabaseRows.list(list, userID: "u").keys))
        // Out of bounds: refused.
        list.tripBudget = TripHubMoney(minor: 7, currency: "GBP")
        list.tripBudget = TripHubMoney(minor: -1, currency: "GBP")
        #expect(list.tripBudget == TripHubMoney(minor: 7, currency: "GBP"))
    }
}

@MainActor
@Suite struct TripHubWriterTests {
    @Test func thePackingListIsTheOneInsideTheTrip() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(context)
        #expect(TripHubFacts.packing(root, in: [root]) == nil)
        let list = try #require(try TripPacking.addList(to: root, in: [root], context: context))
        for (name, edit) in [("Socks", { _ in }), ("Tent", { $0.isChecked = true }), ("Skis", { $0.crossedOutAt = Date() })] as [(String, (ListItem) -> Void)] {
            _ = plan(name, on: nil, in: list, edit)
        }
        let all = [root, list]
        #expect(TripHubFacts.packing(root, in: all) == TripHubPacking(left: 1, total: 2))
        // Home says so, and the hub doesn't take a sock for a plan.
        let fact = HomeFactsCollector.trips(in: all, accountScope: "acct", now: date("2027-04-29")).first
        #expect(fact?.unpacked == 1)
        #expect(TripHubFacts.input(root, in: all, now: date("2027-04-29")).plans?.isEmpty == true)
        #expect(TripHub.make(TripHubFacts.input(root, in: all, now: date("2027-04-29"))).packingLeft == 1)
        // A trip that is itself a packing list can't tell one from a stop.
        root.listType = .packing
        #expect(try TripPacking.addList(to: root, in: all, context: context) == nil)
        #expect(TripHubFacts.packing(root, in: all) == nil)
    }

    @Test func anAcceptedChangeWritesOnlyWhatStillReadsAsItDid() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(context)
        let flight = plan("Flight BA2490", on: "2027-05-01", in: root) {
            $0.startAt = date("2027-05-01", 600)
            $0.endAt = date("2027-05-01", 720)
            $0.place = rome
            $0.bookingRef = "ABC123"
        }
        let other = plan("Lunch", on: "2027-05-02", in: root) { $0.startAt = date("2027-05-02", 780) }
        let said = BookingFacts(type: "flight", reference: "ABC123", number: "BA2490", startDate: "2027-05-01", startTime: "10:00",
                                startZone: "Europe/Rome", endDate: "2027-05-01", endTime: "12:00", endZone: "Europe/Rome", place: "Rome")
        var now = said
        now.startDate = "2027-05-02"; now.endDate = "2027-05-02"; now.place = "Rome Ciampino"; now.cancelBy = "2027-04-20 18:00 Europe/Rome"
        let input = TripBookingEdits.input(flight, captured: now, sentAt: 20, said: BookingSaid(facts: said, sentAt: 10), zoneAssumed: true, in: [root])
        let changes = BookingPlan.compare(input).result.changes
        #expect(Set(changes.map(\.field)) == ["start", "end", "place", "cancelBy"])
        // The person renames the place between the preview and the tap.
        flight.place = Place(name: "Terminal 3", latitude: 41.8, longitude: 12.2)
        let edit = try TripBookingEdits.accept(changes, input, on: flight, remembers: true, in: [root], context: context)
        #expect(edit.kept == ["place"] && Set(edit.applied) == ["start", "end", "cancelBy"])
        #expect(flight.dayDate == "2027-05-02" && flight.startAt == date("2027-05-02", 600) && flight.endAt == date("2027-05-02", 720))
        #expect(flight.place?.name == "Terminal 3" && flight.cancelBy?.zoneAssumed == true && flight.bookingSaid?.facts == now)
        #expect(other.startAt == date("2027-05-02", 780) && !context.hasChanges)
        // The same message again asks for nothing it already did.
        let again = BookingPlan.compare(TripBookingEdits.input(flight, captured: now, sentAt: 20, in: [root])).result.changes
        #expect(!again.contains { ["start", "end", "cancelBy"].contains($0.field) })
    }

    @Test func aNewPlaceDropsTheOldPosition() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(context)
        let dinner = plan("Dinner", on: "2027-05-02", in: root) { $0.place = rome; $0.bookingRef = "TABLE77" }
        let said = BookingFacts(type: "restaurant", reference: "TABLE77", startDate: "2027-05-02", place: "Rome")
        var now = said
        now.place = "Da Enzo"
        let input = TripBookingEdits.input(dinner, captured: now, sentAt: nil, said: BookingSaid(facts: said, sentAt: nil), in: [root])
        let changes = BookingPlan.compare(input).result.changes
        try TripBookingEdits.accept(changes, input, on: dinner, remembers: false, in: [root], context: context)
        #expect(dinner.placeName == "Da Enzo" && dinner.place == nil && dinner.placeTimeZoneID == nil && dinner.bookingSaid == nil)
    }

    @Test func aStaysEndIsItsCheckOutPlan() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(context)
        let zone = TimeZone(identifier: "Europe/Rome")!
        for draft in TripStay.drafts(name: "Hotel Roma", place: rome, first: "2027-05-01", last: "2027-05-03", zone: zone, stopID: "x") {
            TripPlanEdits.addImported(draft, to: root, zone: zone, in: context)
        }
        let checkIn = try #require(root.items.first { $0.name.hasPrefix("Check in") })
        let checkOut = try #require(root.items.first { $0.name.hasPrefix("Check out") })
        #expect(TripBookingEdits.checkIn(for: checkOut, in: [root]).id == checkIn.id)
        checkIn.bookingRef = "HOTEL9"
        let said = BookingFacts(type: "hotel", reference: "HOTEL9", startDate: "2027-05-01", startTime: "15:00", startZone: "Europe/Rome",
                                endDate: "2027-05-03", endTime: "11:00", endZone: "Europe/Rome")
        var now = said
        now.endDate = "2027-05-04"
        let input = TripBookingEdits.input(checkIn, captured: now, sentAt: 2, said: BookingSaid(facts: said, sentAt: 1), in: [root])
        let changes = BookingPlan.compare(input).result.changes
        #expect(changes.map(\.field) == ["end"])
        try TripBookingEdits.accept(changes, input, on: checkIn, remembers: false, in: [root], context: context)
        #expect(checkOut.dayDate == "2027-05-04" && checkOut.startAt == date("2027-05-04", 660) && checkIn.endAt == nil)
        #expect(checkIn.dayDate == "2027-05-01")
        // Cancelled: both are crossed out and stay on the trip.
        try TripBookingEdits.cancel(checkIn, myName: "Sam", in: [root], context: context)
        #expect(checkIn.isCrossedOut && checkOut.isCrossedOut && root.items.count == 2 && checkIn.crossedOutBy == nil)
    }

    @Test func aCopyIsOneNewPersonalTripHoweverOftenItIsTapped() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(context)
        root.isSharedRemotely = true
        root.shareRole = "owner"
        root.sharedAccountScope = "acct"
        root.tripTravellers = 4
        root.tripBudget = TripHubMoney(minor: 100_000, currency: "EUR")
        root.stayDraftJSON = "draft"
        _ = plan("Flight ABC123", on: "2027-05-01", in: root) {
            $0.bookingRef = "ABC123"; $0.costMinor = 9900; $0.currency = "EUR"; $0.assignedTo = "Sam"; $0.isChecked = true
            $0.cancelByText = "2027-04-20 Europe/Rome"; $0.startAt = date("2027-05-01", 600); $0.photoData = Data([1])
            $0.bookingSaidJSON = "{}"
        }
        let packing = try #require(TripTreeEdits.addStop(named: "Packing", place: nil, firstDay: nil, lastDay: nil, under: root, lists: [root], in: context))
        packing.listType = .packing
        _ = plan("Socks", on: nil, in: packing) { $0.isChecked = true }
        try context.save()
        let source = [root, packing], token = UUID()
        let preview = TripCopyWriter.preview(root, in: source, newStartDay: "2028-05-01", parts: ["plans", "places", "lists", "notes", "budget"], token: token,
                                             now: date("2027-06-01"))
        #expect(preview.namesWithReferences.map(\.name) == ["Flight ABC123"])
        let made = try #require(try TripCopyWriter.write(preview.result, source: source, context: context))
        let all = try context.fetch(FetchDescriptor<ClearList>())
        #expect(all.count == 4 && !made.isSharedRemotely && made.shareRole == nil && made.id != root.id && made.accentColorHex == root.accentColorHex)
        #expect(TripTree.days(of: made, in: all).first == "2028-05-01" && made.tripBudget == TripHubMoney(minor: 100_000, currency: "EUR"))
        #expect(made.travellers == nil && made.stayDraftJSON == nil)
        let flight = try #require(made.items.first)
        #expect(flight.dayDate == "2028-05-01" && flight.startAt == date("2028-05-01", 600) && !flight.isChecked)
        #expect(flight.bookingRef == nil && flight.costMinor == nil && flight.assignedTo == nil && flight.photoData == nil)
        #expect(flight.cancelByText == nil && flight.bookingSaidJSON == nil)
        #expect(TripHubFacts.packing(made, in: all) == TripHubPacking(left: 1, total: 1))
        // Tapped again, and after a relaunch with the same code: the same trip, with what was done to it since.
        made.name = "Italy again"
        let again = TripCopyWriter.preview(root, in: source, newStartDay: "2028-05-01", parts: ["plans"], token: token)
        #expect(try TripCopyWriter.write(again.result, source: source, context: context)?.name == "Italy again")
        #expect(try context.fetchCount(FetchDescriptor<ClearList>()) == 4 && context.fetchCount(FetchDescriptor<ListItem>()) == 4)
        // A refused preview writes nothing.
        let refused = TripCopyWriter.preview(root, in: source, newStartDay: "soon", parts: ["plans"], token: UUID())
        #expect(try TripCopyWriter.write(refused.result, source: source, context: context) == nil)
    }

    @Test func anAcceptedDraftBecomesAStaysTwoPlansOnce() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(context)
        let museum = plan("Museum", on: nil, in: root) { $0.place = rome }
        let walk = plan("Walk", on: "2027-05-02", in: root) { $0.place = rome }
        var draft = StayDraft(id: "0a1b2c3d-0000-4000-8000-00000000000f")
        draft.activities = [museum, walk].map { StayDraft.Activity(item: TripHubFacts.id($0.id)) }
        draft.bases = [StayDraft.Base(id: "b1", name: "Hotel Roma", lat: 41.9, lng: 12.5)]
        draft.stays = [StayDraft.Stay(base: "b1", from: "2027-05-01", nights: 3)]
        #expect(try StayDrafts.save(draft, on: root, context: context))
        #expect(StayDrafts.read(root) == .draft(draft))
        // Nothing is on the trip until it is accepted.
        #expect(root.items.count == 2)
        let days = [TripHubFacts.id(museum.id): "2027-05-03", TripHubFacts.id(walk.id): "2027-05-04"]
        let accepted = try #require(try StayDrafts.accept(on: root, days: days, in: [root], context: context))
        #expect(accepted.status == "ok" && accepted.leftAlone == [TripHubFacts.id(walk.id)])
        #expect(museum.dayDate == "2027-05-03" && walk.dayDate == "2027-05-02")
        let stay = root.items.filter { $0.name.hasSuffix("Hotel Roma") }.sorted { ($0.dayDate ?? "") < ($1.dayDate ?? "") }
        #expect(stay.map(\.name) == ["Check in: Hotel Roma", "Check out: Hotel Roma"] && stay.map(\.dayDate) == ["2027-05-01", "2027-05-04"])
        #expect(stay.allSatisfy { $0.costMinor == nil && $0.bookingRef == nil && $0.place?.latitude == 41.9 })
        #expect(StayDrafts.read(root) == .none && root.stayDraftJSON == "" && !context.hasChanges)
        #expect(try StayDrafts.accept(on: root, in: [root], context: context) == nil)
        // The other phone had the same draft: nothing is made twice.
        root.stayDraftJSON = draft.text
        _ = try StayDrafts.accept(on: root, in: [root], context: context)
        #expect(root.items.count == 4)
    }

    @Test func aNewerAppsDraftIsNotWrittenOver() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(context)
        root.stayDraftJSON = #"{"v":2,"id":"x"}"#
        #expect(try !StayDrafts.save(StayDraft(id: "a"), on: root, context: context))
        #expect(try !StayDrafts.save(nil, on: root, context: context))
        #expect(try StayDrafts.accept(on: root, in: [root], context: context) == nil)
        #expect(root.stayDraftJSON == #"{"v":2,"id":"x"}"#)
    }
}
