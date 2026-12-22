//
//  GroupsAndPlacesModelTests.swift
//  ClearlistTests
//
//  What feeds the Groups tab's Invitations (the `share_invites` read and `AttentionInvitesModel`) and the trip hub's saved
//  places (`TripHubFacts.savedPlaces`). The rules themselves are `GroupsAndPlacesVectorTests`'. Android:
//  `InvitationsViewModelTest`, `SupabaseRestTest`, `TripHubViewModelRoomTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
private func stamp(_ offset: TimeInterval) -> String { SupabaseTimestamp.string(from: Date().addingTimeInterval(offset)) }

private func answer(_ status: Int, _ json: Any) -> (Data, URLResponse) {
    let data = (try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8)
    return (data, HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

private func link(_ id: String, _ list: UUID, made: TimeInterval, runsOut: TimeInterval, usedBy: String? = nil) -> [String: Any] {
    ["id": id, "list_id": lower(list), "created_at": stamp(made), "expires_at": stamp(runsOut),
     "used_by": usedBy.map { $0 as Any } ?? NSNull(), "revoked_at": NSNull(), "use_count": usedBy == nil ? 0 : 1, "max_uses": 1]
}

@MainActor
@Suite(.serialized) final class AttentionInvitesModelTests {
    private let device: TreeDevice
    private nonisolated let scope: String
    private let defaults: UserDefaults
    private static let olive = "00000000-0000-4000-8000-0000000000a1"

    init() throws {
        device = try TreeDevice()
        scope = device.scope
        defaults = UserDefaults(suiteName: "attention-\(scope)")!
    }

    deinit {
        TreeDevice.removeDefaults(scope: scope)
        UserDefaults.standard.removePersistentDomain(forName: "attention-\(scope)")
    }

    private func now() -> Int { Int(Date().timeIntervalSince1970) }

    private func serve(_ rows: [[String: Any]], status: Int = 200) {
        device.server.intercept = { request in
            request.url?.path == "/rest/v1/share_invites" ? answer(status, status == 200 ? rows : ["message": "no"]) : nil
        }
    }

    private func read(_ model: AttentionInvitesModel, _ lists: [ClearList]) async {
        await model.refresh { try await self.device.engine.inviteLinks(for: lists) }
    }

    @Test func onlyOwnedListsAreAskedAboutAndOnlyTheNewestLinkCounts() async throws {
        let mine = device.sharedList("Party")
        let second = device.sharedList("Home")
        let theirs = device.sharedList("Holiday", role: "editor", owner: Self.olive)
        try await device.start()
        serve([link("old", mine.id, made: -6 * 86_400, runsOut: 3_600),
               link("used", mine.id, made: -86_400, runsOut: 5 * 86_400, usedBy: Self.olive),
               link("soon", second.id, made: -6 * 86_400, runsOut: 3_600)])
        let model = AttentionInvitesModel(defaults: defaults)
        await read(model, [mine, second, theirs])

        #expect(model.rows(opened: false, now: now()).map(\.inviteID) == ["soon"])
        let asked = device.server.log.filter { $0.contains("/share_invites?") }
        #expect(asked.count == 1)
        let query = try #require(asked.first)
        #expect(query.contains("list_id=in.(\([lower(mine.id), lower(second.id)].sorted().joined(separator: ",")))"))
        #expect(!query.contains(lower(theirs.id)))
        #expect(query.contains("expires_at=gt.") && query.contains("select=id,list_id,created_at,expires_at,used_by,revoked_at,use_count,max_uses"))

        model.dismiss("soon")
        #expect(model.rows(opened: false, now: now()).isEmpty)
        #expect(AttentionInvitesModel(defaults: defaults).dismissed == ["soon"])
    }

    @Test func nothingOwnedAsksNothing() async throws {
        let theirs = device.sharedList("Holiday", role: "editor", owner: Self.olive)
        let local = ClearList(name: "Shop", emoji: "🛒", accentColorHex: "#007AFF")
        device.context.insert(local)
        try await device.start()
        let model = AttentionInvitesModel(defaults: defaults)
        await read(model, [theirs, local])
        #expect(model.links.isEmpty)
        #expect(device.server.count("GET /rest/v1/share_invites") == 0)
    }

    @Test func aRefusalOrNoNetworkShowsNothingAndKeepsTheOpenedInvitation() async throws {
        let mine = device.sharedList("Party")
        try await device.start()
        let model = AttentionInvitesModel(defaults: defaults)
        serve([link("soon", mine.id, made: -86_400, runsOut: 3_600)])
        await read(model, [mine])
        #expect(model.links.count == 1)

        serve([], status: 500)
        await read(model, [mine])
        #expect(model.links.isEmpty)

        device.server.offline = true
        await read(model, [mine])
        #expect(model.rows(opened: true, now: now()).map(\.kind) == [.opened])
    }
}

@MainActor
@Suite struct SavedPlacesFactsTests {
    @Test func theTripsIdeasPlacedPlansAndPlacedListItems() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let trip = ClearList(name: "Italy", emoji: "🧭", accentColorHex: "#2DD4BF")
        trip.layout = TripLayout.itinerary
        trip.eventDate = Date(timeIntervalSince1970: 1_809_259_200)      // 2027-05-02
        trip.eventEndDate = Date(timeIntervalSince1970: 1_809_432_000)   // 2027-05-04
        context.insert(trip)
        let packing = ClearList(name: "Packing", emoji: "🧳", accentColorHex: "#2DD4BF")
        packing.listType = .packing
        packing.parentListID = trip.id
        packing.rootListID = trip.id
        context.insert(packing)
        let forum = Place(name: "Forum", latitude: 41.89, longitude: 12.48)
        let day = try #require(TripTree.days(of: trip, in: [trip, packing]).first)
        func item(_ name: String, in list: ClearList, on day: String? = nil, at place: Place? = nil, crossed: Bool = false) {
            let item = ListItem(name: name, sortOrder: list.items.count)
            item.dayDate = day
            item.place = place
            if crossed { item.crossedOutAt = Date() }
            list.items.append(item)
        }
        item("Gelato", in: trip)
        item("Walk", in: trip, on: day)                       // a plan with no place
        item("Tour", in: trip, on: day, at: forum)
        item("Old", in: trip, crossed: true)
        item("Socks", in: packing)                            // a list item with no place
        item("Adapter", in: packing, at: Place(name: "Shop", latitude: 1, longitude: 1))
        try context.save()

        let rows = SavedPlaces.rows(TripHubFacts.savedPlaces(trip, in: [trip, packing]))
        #expect(rows.map(\.title) == ["Gelato", "Shop", "Forum"])
        #expect(rows.map(\.list) == [nil, "Packing", nil])
        #expect(rows.map(\.day) == [nil, nil, day])
    }
}
