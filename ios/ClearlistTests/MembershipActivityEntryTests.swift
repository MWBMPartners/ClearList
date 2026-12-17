//
//  MembershipActivityEntryTests.swift
//  ClearlistTests
//
//  The activity feed's two ownership rows (run-notes loop-members-client-spec.md §5, §7): `owner_changed` and
//  `became_owner`. Android ports these under the same names (`CollaborationTest`).
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ActivityEntryTests {
    private func row(_ action: String, target: String? = nil, by: String = "Olive") throws -> ListActivityRow {
        var object: [String: Any] = ["id": UUID().uuidString, "user_id": UUID().uuidString.lowercased(), "user_name": by,
                                     "action": action, "item_name": NSNull(), "item_emoji": NSNull(),
                                     "created_at": "2026-12-17T10:00:00Z"]
        object["target_name"] = target ?? NSNull()
        return try JSONDecoder().decode(ListActivityRow.self, from: JSONSerialization.data(withJSONObject: object))
    }

    @Test func ownerChangedReadsMadeTargetTheOwner() throws {
        let entry = try #require(SharedListSyncEngine.shared.activityEntry(from: try row("owner_changed", target: "Ada")))
        #expect(entry.collaboratorName == "Olive" && entry.description == "made Ada the owner")
        #expect("\(entry.collaboratorName) \(entry.description)" == "Olive made Ada the owner")
        #expect(TripAIText.madeOwnerPhrase("Ada") == "made Ada the owner")
        let nameless = try #require(SharedListSyncEngine.shared.activityEntry(from: try row("owner_changed")))
        #expect(nameless.description == "made someone the owner")
    }

    @Test func becameOwnerReadsIsNowTheOwner() throws {
        let entry = try #require(SharedListSyncEngine.shared.activityEntry(from: try row("became_owner", by: "Ada")))
        #expect("\(entry.collaboratorName) \(entry.description)" == "Ada is now the owner")
        #expect(TripAIText.becameOwnerPhrase == "is now the owner")
        // The owner's leave writes `left` just before `became_owner`.
        let left = try #require(SharedListSyncEngine.shared.activityEntry(from: try row("left")))
        #expect("\(left.collaboratorName) \(left.description)" == "Olive left the list")
    }

    @Test func unknownActionsStillDropped() throws {
        #expect(SharedListSyncEngine.shared.activityEntry(from: try row("made_up")) == nil)
        #expect(SharedListSyncEngine.shared.activityEntry(from: try row("owner_transferred")) == nil)
    }
}
