//
//  GroupsAndPlacesVectorTests.swift
//  ClearlistTests
//
//  `AttentionInviteVectors.json` (the Groups tab's Invitations) and `SavedPlaceVectors.json` (the trip hub's saved
//  places), which Android's `AttentionInvitesTest` and `SavedPlacesTest` read too; and the dismissed links' storage.
//

import Foundation
import Testing
@testable import Clearlist

private func vectors<T: Decodable>(_ name: String, _ type: T.Type) throws -> T {
    let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent(name)
    return try JSONDecoder().decode(type, from: Data(contentsOf: url))
}

struct GroupsAndPlacesVectorTests {
    private struct Invites: Decodable {
        struct Link: Decodable { var id: String, listID: String, created: Int, expires: Int, used: Bool, revoked: Bool }
        struct Row: Decodable, Equatable { var kind: String, inviteID: String?, listID: String? }
        struct Case: Decodable { var name: String, now: Int, opened: Bool, links: [Link], dismissed: [String], expect: [Row] }
        var cases: [Case]
    }

    private struct Places: Decodable {
        struct Entry: Decodable {
            var id: String, name: String, placeName: String?, lat: Double?, lng: Double?, mapsID: String?, day: String?
            var list: String?, crossedOut: Bool?
        }
        struct Row: Decodable, Equatable { var id: String, title: String, day: String?, list: String? }
        struct Case: Decodable { var name: String, entries: [Entry], expect: [Row] }
        var cases: [Case]
    }

    @Test func invitationsNeedingAttention() throws {
        let cases = try vectors("AttentionInviteVectors.json", Invites.self).cases
        #expect(cases.count == 15)
        for test in cases {
            let links = test.links.map {
                AttentionInvites.Link(id: $0.id, listID: $0.listID, created: $0.created, expires: $0.expires,
                                      used: $0.used, revoked: $0.revoked)
            }
            let rows = AttentionInvites.rows(opened: test.opened, links: links, dismissed: Set(test.dismissed), now: test.now)
            #expect(rows.map { Invites.Row(kind: $0.kind.rawValue, inviteID: $0.inviteID, listID: $0.listID) } == test.expect,
                    "\(test.name)")
        }
    }

    @Test func savedPlacesEachOnce() throws {
        let cases = try vectors("SavedPlaceVectors.json", Places.self).cases
        #expect(cases.count == 10)
        for test in cases {
            let entries = test.entries.map {
                SavedPlaces.Entry(id: $0.id, name: $0.name, placeName: $0.placeName, lat: $0.lat, lng: $0.lng, mapsID: $0.mapsID,
                                  day: $0.day, list: $0.list, crossedOut: $0.crossedOut ?? false)
            }
            let rows = SavedPlaces.rows(entries).map { Places.Row(id: $0.id, title: $0.title, day: $0.day, list: $0.list) }
            #expect(rows == test.expect, "\(test.name)")
        }
    }

    @Test func aDismissedLinkStaysDismissedUntilTheAccountIsLeft() {
        let defaults = UserDefaults(suiteName: "dismissed-invites-test")!
        defaults.removePersistentDomain(forName: "dismissed-invites-test")
        DismissedInvites.add("a", in: defaults)
        DismissedInvites.add("b", in: defaults)
        #expect(DismissedInvites.all(in: defaults) == ["a", "b"])
        SupabaseManager.forgetOpenRequests(in: defaults)
        #expect(DismissedInvites.all(in: defaults).isEmpty)
    }
}
