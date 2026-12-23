import Foundation
import SwiftData
import Testing
@testable import Clearlist

private final class AskExtrasBundleToken {}

private func vectors(_ name: String) throws -> [String: Any] {
    let url = try #require(Bundle(for: AskExtrasBundleToken.self).url(forResource: name, withExtension: "json"))
    return try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
}

private func rows(_ value: Any?) throws -> [[String: Any]] { try #require(value as? [[String: Any]]) }

/// The shared cases of `AskExtrasVectors.json`.
@Suite struct AskExtrasVectorTests {
    @Test func followUps() throws {
        for row in try rows(try vectors("AskExtrasVectors")["followUp"]) {
            var earlier = row["earlier"] as? String ?? ""
            if let repeated = row["earlierRepeat"] as? [Any] {
                earlier = String(repeating: repeated[0] as! String, count: repeated[1] as! Int)
            }
            let out = AskFollowUp.command(earlier: earlier, follow: row["follow"] as! String)
            #expect(out.text == row["text"] as? String)
            #expect(out.includesEarlier == row["includes"] as? Bool)
        }
    }

    @Test func offTopic() throws {
        for row in try rows(try vectors("AskExtrasVectors")["offTopic"]) {
            let question = row["question"] as! String
            #expect(AskTopic.isClearlyOff(question, names: row["names"] as! [String]) == row["off"] as! Bool, "\(question)")
        }
    }

    @Test func bookingMoves() throws {
        let all = try #require(try vectors("AskExtrasVectors")["bookingMove"] as? [String: Any])
        let things = try rows(all["things"]).map {
            BookingMove.Thing(id: $0["id"] as! String, name: $0["name"] as! String, placeID: $0["place"] as! String, booked: $0["booked"] as! Bool)
        }
        let trips = try rows(all["trips"]).map { BookingMove.Trip(id: $0["id"] as! String, name: $0["name"] as! String) }
        for row in try rows(all["cases"]) {
            let match = BookingMove.read(row["text"] as! String, things: things, trips: trips)
            #expect(match?.items == row["items"] as? [String], "\(row["name"] as! String)")
            #expect(match?.trips == row["trips"] as? [String], "\(row["name"] as! String)")
        }
    }

    @Test func everyScreenHasTwoOrThreeSuggestionsAndNoneIsCalledOffTopic() {
        for screen: AskSuggestions.Screen in [.home, .groceryList, .list, .dinnerParty, .mealPlan, .project] {
            let all = AskSuggestions.forScreen(screen)
            #expect((2...3).contains(all.count))
            #expect(all.allSatisfy { !AskTopic.isClearlyOff($0, names: []) })
        }
    }
}

// MARK: - In the app

private final class Silent: AskTransport {
    var bodies = 0
    func post(_ body: [String: Any], timeout: TimeInterval) async throws -> (status: Int, data: Data) {
        bodies += 1
        return (500, Data())
    }
}

@MainActor
private struct Store {
    let container: ModelContainer
    var context: ModelContext { container.mainContext }
    var actions: AskActions { AskActions(context: context, smartSuggestions: false) }

    init() throws {
        container = try ModelContainer(
            for: ClearList.self, ListItem.self, AppliedInboxOperation.self, StoreLayout.self, PurchaseHistory.self, Receipt.self,
            ReceiptItem.self, HouseholdMember.self, UserCustomItem.self, CustomEmojiMapping.self, Recipe.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    }

    func list(_ name: String, _ type: ListType = .general, items: [String] = []) throws -> ClearList {
        let list = ClearList(name: name, listType: type)
        context.insert(list)
        for (order, name) in items.enumerated() {
            let item = ListItem(name: name, emoji: "", sortOrder: order)
            context.insert(item)
            list.addItem(item)
        }
        try context.save()
        return list
    }

    func session(_ question: String, transport: Silent, pickedIDs: [String] = [], composes: Bool = false) -> AskSession {
        AskSession(question: question, status: AskStatus(available: true, consent: true, consentVersion: 1),
                   client: AskClient(transport: transport), actions: actions,
                   ledger: AskAppliedLedger(defaults: UserDefaults(suiteName: "AskExtras.\(UUID().uuidString)")!, scope: "t"),
                   pickedIDs: pickedIDs, composes: composes)
    }
}

@MainActor
@Suite struct AskEntryTests {
    @Test func openedOnAListItIsChosenAndNothingGoesUntilSend() throws {
        let store = try Store()
        let list = try store.list("Groceries", .grocery, items: ["Milk"])
        let transport = Silent()
        let session = store.session("", transport: transport, pickedIDs: [AskActions.id(list.id)], composes: true)
        session.start()
        #expect(session.stage == .composing)
        #expect(session.scopeName == "Groceries")
        #expect(session.suggestions == AskSuggestions.forScreen(.groceryList))
        session.draft = "What is left to buy?"
        session.submit()
        guard case .preview(let plan) = session.stage else { Issue.record("no preview"); return }
        #expect(plan.records.map(\.title) == ["Groceries"])
        #expect(!session.isOffTopic)
        #expect(transport.bodies == 0)
    }

    @Test func aShortcutsWordsFillTheFieldAndAnOffTopicOneIsSaidSo() throws {
        let store = try Store()
        let transport = Silent()
        let defaults = UserDefaults(suiteName: "AskShortcut.\(UUID().uuidString)")!
        AskShortcut.request("What is the capital of France?", in: defaults)
        let words = AskShortcut.take(in: defaults)
        #expect(AskShortcut.take(in: defaults).isEmpty)
        let session = store.session(words, transport: transport, composes: true)
        session.start()
        #expect(session.stage == .composing && session.draft == words)
        session.submit()
        #expect(session.isOffTopic)
        guard case .preview = session.stage else { Issue.record("it can still be sent"); return }
        #expect(transport.bodies == 0)
    }

    @Test func aBookingMovesIntoATripOnlyOnTheTapAndComesBack() throws {
        let store = try Store()
        let list = try store.list("Nights out", items: ["Theatre tickets"])
        let item = try #require(list.items.first)
        item.bookingRef = "AB12"
        item.notes = "Row C"
        let trip = try store.list("London trip")
        trip.layout = TripLayout.itinerary
        try store.context.save()

        let card = try #require(store.actions.bookingMove("Move my theatre booking into the London trip"))
        #expect(card.buttons.map(\.title) == ["Move"])
        #expect(store.actions.items(of: list).count == 1 && store.actions.items(of: trip).isEmpty)
        guard case .moveBooking(let itemID, let tripID) = card.buttons[0].press,
              case .done(let change) = store.actions.moveBooking(itemID: itemID, tripID: tripID) else {
            Issue.record("not moved"); return
        }
        #expect(store.actions.items(of: list).isEmpty)
        let moved = try #require(store.actions.items(of: trip).first)
        #expect(moved.bookingRef == "AB12" && moved.notes == "Row C")
        #expect(change.undo?() == "Undone.")
        #expect(store.actions.items(of: list).map(\.name) == ["Theatre tickets"])
        #expect(store.actions.items(of: trip).isEmpty)
    }

    /// Security review 2, F2: the move and its Undo lose nothing, and the card names what members will see.
    @Test func aMovedBookingKeepsItsDetailsNamesThemFirstAndUndoRestoresIt() throws {
        let store = try Store()
        let list = try store.list("Nights out", items: ["Theatre tickets"])
        let item = try #require(list.items.first)
        let facts = #"{"v":1,"fields":[{"id":"f1","label":"Member","kind":"text","text":"made-up 42"}]}"#
        (item.bookingRef, item.link, item.factsJSON) = ("AB12", "https://example.com/seats", facts)
        let kept = try store.list("Kept", items: ["Seats"])
        let row = try #require(kept.items.first)
        row.sameItemID = item.id
        let trip = try store.list("London trip")
        trip.layout = TripLayout.itinerary
        // The scope that shows while signed out, so the test doesn't depend on who is signed in on the simulator.
        (trip.isSharedRemotely, trip.sharedAccountScope, trip.shareRole) = (true, "uitest-votes", "owner")
        try store.context.save()

        // The server has the details column, so members get them.
        let card = try UniversalColumns.$override.withValue(true) {
            try #require(store.actions.bookingMove("Move my theatre booking into the London trip"))
        }
        #expect(card.rows.contains { $0.text == "Others on London trip will see it, with its booking reference, link and details." })
        guard case .moveBooking(let itemID, let tripID) = card.buttons[0].press,
              case .done(let change) = store.actions.moveBooking(itemID: itemID, tripID: tripID) else {
            Issue.record("not moved"); return
        }
        let moved = try #require(store.actions.items(of: trip).first)
        #expect(moved.factsJSON == facts && moved.link == "https://example.com/seats")
        #expect(row.sameItemID == moved.id)
        #expect(change.undo?() == "Undone.")
        let back = try #require(store.actions.items(of: list).first)
        #expect(back.factsJSON == facts && back.bookingRef == "AB12" && back.link == "https://example.com/seats")
        #expect(row.sameItemID == back.id)
    }
}
