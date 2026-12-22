//
//  SmartCaptureTests.swift
//  ClearlistTests
//
//  V2's capture button (A12, UNI-01): where a capture was started goes with it, pasted words and addresses are saved,
//  codes on a picture are kept as text without their secrets, and a waiting capture can be filed by hand.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func outbox() -> InboxOutbox {
    InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("capture-\(UUID().uuidString)"))
}

@MainActor
@Suite struct SmartCaptureTests {
    @Test func whereItWasStartedGoesInTheEnvelope() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let list = ClearList(name: "Bathroom")
        var capture = InboxAppCapture(outbox: box, scope: { "alice" }, smartFilingEnabled: { true })
        capture.origin = InboxOrigin(list)
        #expect(capture.savePasted("Sage tiles, 20 x 20").savedCount == 1)
        capture.origin = nil
        #expect(capture.savePasted("https://example.org/tile").savedCount == 1)
        let items = try box.pendingUpload(scope: "alice")
        #expect(items.map(\.kind) == [.text, .url])
        let plans = InboxEnvelopeBuilder.plans(for: items, outbox: box, deviceID: UUID())
        #expect(plans.map(\.envelope.origin) == [InboxOrigin(kind: "list", id: list.id.uuidString.lowercased()), nil])
        let first = String(decoding: try plans[0].envelope.encoded(), as: UTF8.self)
        #expect(first.contains("\"origin\""))
        #expect(!String(decoding: try plans[1].envelope.encoded(), as: UTF8.self).contains("origin"))
    }

    @Test func aStopBelongsToItsTrip() {
        let trip = ClearList(name: "Italy")
        trip.layout = TripLayout.itinerary
        let stop = ClearList(name: "Rome")
        stop.parentListID = trip.id
        stop.rootListID = trip.id
        #expect(InboxOrigin(stop) == InboxOrigin(kind: "trip", id: trip.id.uuidString.lowercased()))
    }

    @Test func anItemIsItsOwnOrigin() {
        let item = ListItem(name: "Tile")
        #expect(InboxOrigin(item) == InboxOrigin(kind: "item", id: item.id.uuidString.lowercased()))
    }

    @Test func universalIsReadFromTheStateAndIsFalseWithoutIt() throws {
        func reply(_ extra: String) throws -> Bool {
            let json = "{\"cursor\":null,\"more\":false,\"unresolved\":0,\"imports\":[],\"actions\":[]\(extra)}"
            return try JSONDecoder().decode(InboxStateReply.self, from: Data(json.utf8)).universal
        }
        #expect(try reply(",\"universal\":true") == true)
        #expect(try reply("") == false)
    }

    @Test func pastingWithSmartFilingOffOrAsAGuestSavesNothing() throws {
        let box = outbox()
        #expect(InboxAppCapture(outbox: box, scope: { "alice" }, smartFilingEnabled: { false }).savePasted("x").smartFilingOff)
        #expect(InboxAppCapture(outbox: box, scope: { "guest" }, smartFilingEnabled: { true }).savePasted("x").signInRequired)
    }

    @Test func codesAreKeptAsTextWithoutSecrets() {
        #expect(InboxOCR.adding(codes: [], to: "Menu") == "Menu")
        let text = InboxOCR.adding(codes: ["WIFI:T:WPA;S:Cafe;P:pa\\;ss;;", "otpauth://totp/x?secret=AAAA", "5012345678900",
                                           "5012345678900"], to: "Menu")
        #expect(text == "Code: WIFI:T:WPA;S:Cafe;;\nCode: 5012345678900\nMenu")
    }

    @Test func aWaitingCaptureCanBeFiledByHand() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let list = ClearList(name: "Days Out")
        context.insert(list)
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let waiting = try box.enqueueText("Steam rally\n3 May", scope: "alice", captureID: UUID(), channel: InboxAppCapture.channel)
        let words = FileByHand.words(waiting, in: box)
        #expect(FileByHand.suggestedName(waiting, words: words) == "Steam rally")
        #expect(FileByHand.save(waiting, name: " ", to: list, photo: nil, words: words, outbox: box, in: context) == nil)
        #expect(try box.items(scope: "alice").count == 1)
        let item = try #require(FileByHand.save(waiting, name: "Steam rally", to: list, photo: nil, words: words, outbox: box,
                                                in: context))
        #expect(item.list?.id == list.id && item.notes == words)
        #expect(try box.items(scope: "alice").isEmpty)
    }
}
