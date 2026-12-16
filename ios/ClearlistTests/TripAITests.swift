import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor @Suite struct TripAITests {
    private func fixture() throws -> (ModelContext, ClearList) {
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let trip = ClearList(name: "Paris", emoji: "🧭")
        trip.layout = TripLayout.itinerary
        trip.eventDate = ISO8601DateFormatter().date(from: "2027-03-01T12:00:00Z")
        trip.eventEndDate = ISO8601DateFormatter().date(from: "2027-03-03T12:00:00Z")
        context.insert(trip)
        return (context, trip)
    }
    private func state(trip: ClearList, status: String) throws -> TripAIState {
        let object: [String: Any] = ["tripId": trip.id.uuidString.lowercased(), "available": true, "ownerId": "owner",
            "canManage": true, "adminIds": [], "alwaysAllow": false, "members": [], "run": NSNull(), "suggestions": [[
                "id": "proposal", "revision": 1, "listId": trip.id.uuidString.lowercased(), "name": "Museum 12:30",
                "dayDate": "2027-03-01", "startAt": "2027-03-01T09:00:00Z", "endAt": "2027-03-01T10:00:00Z",
                "zone": "Europe/Paris", "place": NSNull(), "reason": "History", "travelMinutes": 15, "travelMode": "walk",
                "needsChecking": true, "status": status, "pollOpen": true, "interested": 2, "notInterested": 1,
                "myVote": NSNull(), "acceptedItemId": "10000000-0000-4000-8000-000000000001"]]]
        return try JSONDecoder().decode(TripAIState.self, from: JSONSerialization.data(withJSONObject: object))
    }
    @Test func snapshotExcludesPrivateNotesAndBookingReferences() throws {
        let (context, trip) = try fixture()
        let item = TripPlanEdits.addPlan(PlanDraft(name: "Museum"), day: "2027-03-01", to: trip,
            days: ["2027-03-01"], zone: .gmt, in: context)!
        item.notes = "SECRET NOTE"; item.bookingRef = "SECRET REFERENCE"
        let payload = TripAI.snapshot(root: trip, lists: [trip])
        let text = String(decoding: try JSONSerialization.data(withJSONObject: payload), as: UTF8.self)
        #expect(text.contains("Museum"))
        #expect(!text.contains("SECRET"))
        #expect(!text.contains("bookingRef"))
        #expect(!text.contains("notes"))
    }
    @Test func unacceptedDraftNeverCreatesAnOrdinaryItem() throws {
        let (context, trip) = try fixture()
        try TripAI.applyAccepted(state(trip: trip, status: "suggested"), lists: [trip], context: context)
        #expect(trip.items.isEmpty)
    }
    @Test func acceptingIsIdempotentAndDoesNotMoveExistingPlans() throws {
        let (context, trip) = try fixture()
        let fixed = TripPlanEdits.addPlan(PlanDraft(name: "Booking", startMinute: 600), day: "2027-03-01", to: trip,
            days: ["2027-03-01"], zone: .gmt, in: context)!
        let original = fixed.startAt
        let reply = try state(trip: trip, status: "accepted")
        let applied = try TripAI.applyAccepted(reply, lists: [trip], context: context)
        try TripAI.applyAccepted(reply, lists: [trip], context: context)
        #expect(trip.items.count == 2)
        #expect(fixed.startAt == original)
        let accepted = trip.items.first { $0.id.uuidString.lowercased() == reply.suggestions[0].acceptedItemId }!
        #expect(accepted.name == "Museum 12:30")
        #expect(accepted.startAt == reply.suggestions[0].start)
        // A later local deletion is not undone by a repeated server response.
        trip.items.removeAll { $0.id == accepted.id }; context.delete(accepted)
        try TripAI.applyAccepted(reply, lists: [trip], context: context, excluding: applied)
        #expect(trip.items.count == 1)
    }
}
