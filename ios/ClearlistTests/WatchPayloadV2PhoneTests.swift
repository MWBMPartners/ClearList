import Foundation
import Testing
@testable import Clearlist

/// The phone's side of Watch context v2 and the new Watch messages (docs/widgets/DESIGN.md W32, §8.2). No Watch session.
@MainActor
@Suite struct WatchPayloadV2PhoneTests {
    private func plan(_ id: String, in seconds: TimeInterval, now: Date) -> NowNextEntry {
        let start = now.addingTimeInterval(seconds)
        return NowNextEntry(tripID: "T", tripName: "Trip", tripEmoji: "🧭", accentColorHex: "#2DD4BF", stopID: "S", day: "2026-06-02",
                            planID: id, planName: id, start: start, leaveBy: nil, caption: id, startText: "11:00", journey: nil, modeSymbol: nil)
    }

    private func list(_ id: String, items: Int = 2, canAdd: Bool? = true, readOnly: Bool = false) -> WidgetListSnapshot {
        WidgetListSnapshot(id: id, name: id, emoji: "🛒", accentColorHex: "#34C759", isPinned: true,
                           items: (0..<items).map { WidgetItemSnapshot(id: "i\($0)", name: "Item \($0)", emoji: "", quantity: 1, unit: "each", isChecked: false) },
                           accountScope: "alice", isReadOnly: readOnly, canAdd: canAdd)
    }

    @Test func theContextCarriesV2AndKeepsTheOldKeys() throws {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let context = try #require(WatchPayload.context(lists: [list("L1")], groceryListID: "L1", accountScope: "alice", style: "soft",
                                                        nowNext: [plan("p1", in: 600, now: now)]))
        #expect(context["v"] as? Int == 2 && context["style"] as? String == "soft")
        #expect(context["accountScope"] as? String == "alice" && context["groceryListID"] as? String == "L1")
        #expect((context["lists"] as? Data) != nil && (context["nowNext"] as? Data) != nil && context["timestamp"] is Double)
    }

    @Test func keysWithNothingToSayAreLeftOut() throws {
        let context = try #require(WatchPayload.context(lists: [list("L1")], groceryListID: "", accountScope: "alice", style: nil, nowNext: []))
        #expect(context["style"] == nil)
        #expect((context["nowNext"] as? Data).flatMap { String(data: $0, encoding: .utf8) } == "[]")
    }

    @Test func atMostFourPlansThatHaveNotStartedGoSoonestFirst() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let entries = [plan("late", in: 5_000, now: now), plan("past", in: -60, now: now), plan("a", in: 100, now: now),
                       plan("b", in: 200, now: now), plan("c", in: 300, now: now), plan("d", in: 400, now: now)]
        #expect(WatchPayload.upcoming(entries, now: now).map(\.planID) == ["a", "b", "c", "d"])
    }

    @Test func theNowNextDataComesOffTheListsBudget() throws {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let nowNext = [plan("p1", in: 600, now: now)]
        let nowNextSize = try #require(WatchPayload.encodedNowNext(nowNext)).count
        let lists = [list("L1", items: 40)]
        let size = try #require(WatchPayload.encoded(lists)).count
        // Exactly what is left fits; one byte less does not.
        #expect(WatchPayload.context(lists: lists, groceryListID: "", accountScope: "a", style: nil, nowNext: nowNext) != nil)
        #expect(WatchPayload.encoded(lists, byteLimit: size) != nil && WatchPayload.encoded(lists, byteLimit: size - 1) == nil)
        #expect(nowNextSize > 0 && WatchPayload.byteLimit - nowNextSize < WatchPayload.byteLimit)
    }

    @Test func complicationTransfersAreRationed() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        func should(_ fingerprint: String = "5|p1", last: String? = "4|p1", sentAgo: TimeInterval? = 3_600, remaining: Int = 40, enabled: Bool = true) -> Bool {
            ComplicationTransferPolicy.shouldSend(fingerprint: fingerprint, last: last, lastSentAt: sentAgo.map { now.addingTimeInterval(-$0) },
                                                  now: now, remaining: remaining, isComplicationEnabled: enabled)
        }
        #expect(should())
        #expect(!should(last: "5|p1"), "nothing changed")
        #expect(!should(sentAgo: 600), "less than 20 minutes ago")
        #expect(should(sentAgo: nil))
        #expect(!should(remaining: 5), "more than 5 must remain")
        #expect(should(remaining: 6))
        #expect(!should(enabled: false))
        let primary = list("L1", items: 3)
        #expect(ComplicationTransferPolicy.fingerprint(primary: primary, nextPlanID: "p1") == "3|p1")
        #expect(ComplicationTransferPolicy.fingerprint(primary: nil, nextPlanID: nil) == "-1|")
    }

    // MARK: Messages

    @Test func anAddMessageIsRead() throws {
        let op = UUID()
        let message: [String: Any] = ["type": "add", "listID": "L1", "text": "eggs, milk", "accountScope": "alice", "operationID": op.uuidString]
        let read = try #require(WatchConnectivityService.add(in: message))
        #expect(read.add.listID == "L1" && read.add.text == "eggs, milk" && read.operationID == op && read.scope == "alice")
        var missing = message; missing["text"] = nil
        #expect(WatchConnectivityService.add(in: missing) == nil)
        var bad = message; bad["operationID"] = "nope"
        #expect(WatchConnectivityService.add(in: bad) == nil)
    }

    @Test func aReviewMessageNeedsAKnownActionAndRealIDs() throws {
        let item = UUID().uuidString, list = UUID().uuidString
        let message: [String: Any] = ["type": "review", "listID": list, "itemIDs": [item, item, "junk"], "action": "reject",
                                      "accountScope": "alice", "operationID": UUID().uuidString]
        let read = try #require(WatchConnectivityService.review(in: message))
        #expect(read.review.action == "reject" && read.review.itemIDs == [item.lowercased()] && read.review.listID == list.lowercased())
        var withdraw = message; withdraw["action"] = "withdraw"
        #expect(WatchConnectivityService.review(in: withdraw) == nil, "only confirm and reject come from the Watch")
        var none = message; none["itemIDs"] = ["junk"]
        #expect(WatchConnectivityService.review(in: none) == nil)
    }

    @Test func aReviewIsAnsweredByItsOutcome() {
        let op = UUID().uuidString
        #expect(WatchConnectivityService.reviewReply(.approved, operation: op, scope: "a")["type"] as? String == "queueAccepted")
        #expect(WatchConnectivityService.reviewReply(.queued, operation: op, scope: "a")["type"] as? String == "queueAccepted")
        let refused = WatchConnectivityService.reviewReply(.refused(notice: "Sign in to ClearList to approve."), operation: op, scope: "a")
        #expect(refused["type"] as? String == "queueRejected" && refused["message"] as? String == "Sign in to ClearList to approve.")
        #expect(refused["operationID"] as? String == op && refused["accountScope"] as? String == "a")
    }

    @Test func anAddToAClosedListIsRejectedWithTheRule() {
        let op = UUID()
        let add = WatchAddQueueItem(listID: "L1", text: "eggs", requestedAt: .now)
        for closed in [list("L1", canAdd: false), list("L1", readOnly: true)] {
            let out = WatchConnectivityService.acceptAdd(add, operation: op.uuidString, operationID: op, scope: "alice", lists: [closed])
            #expect(out.reply["type"] as? String == "queueRejected" && out.failure == ItemRules.addRefusal)
        }
        let unknown = WatchConnectivityService.acceptAdd(add, operation: op.uuidString, operationID: op, scope: "alice", lists: [])
        #expect(unknown.reply["type"] as? String == "queueRejected")
        let empty = WatchConnectivityService.acceptAdd(WatchAddQueueItem(listID: "L1", text: " , ", requestedAt: .now),
                                                       operation: op.uuidString, operationID: op, scope: "alice", lists: [list("L1")])
        #expect(empty.reply["type"] as? String == "queueRejected" && empty.failure == nil)
    }
}
