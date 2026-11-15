import Foundation
import SwiftData
import Testing
@testable import Clearlist

@Suite struct RealtimeJoinRefTests {
    @Test func framesTaggedWithASupersededJoinAreStale() {
        #expect(!RealtimeClient.belongsToCurrentJoin(event: "phx_close", ref: "3", joinRef: "3", currentJoinRef: "7"))
        #expect(!RealtimeClient.belongsToCurrentJoin(event: "postgres_changes", ref: nil, joinRef: "3", currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "postgres_changes", ref: nil, joinRef: "7", currentJoinRef: "7"))
    }

    @Test func v1LifecycleEventsWithoutJoinRefAreMatchedByRef() {
        #expect(!RealtimeClient.belongsToCurrentJoin(event: "phx_close", ref: "3", joinRef: nil, currentJoinRef: "7"))
        #expect(!RealtimeClient.belongsToCurrentJoin(event: "phx_error", ref: "3", joinRef: nil, currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "phx_close", ref: "7", joinRef: nil, currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "phx_error", ref: nil, joinRef: nil, currentJoinRef: "7"))
    }

    @Test func v1DataFramesAndOtherRepliesAreKept() {
        #expect(RealtimeClient.belongsToCurrentJoin(event: "postgres_changes", ref: nil, joinRef: nil, currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "presence_diff", ref: nil, joinRef: nil, currentJoinRef: "7"))
        #expect(RealtimeClient.belongsToCurrentJoin(event: "phx_reply", ref: "9", joinRef: nil, currentJoinRef: "7"))
    }

    @Test func backoffDoublesThenCapsAtThirtySeconds() {
        #expect((0...6).map { RealtimeClient.backoffDelay(attempt: $0) } == [1, 2, 4, 8, 16, 30, 30])
        #expect(RealtimeClient.backoffDelay(attempt: 5_000) == 30)
    }
}

// MARK: - Frames (IOS-T12)

/// A client with one channel and no socket: the test sends its joins (`sendJoin` keeps only the ref) and delivers the
/// server's frames as text (`receive(text:)`, the socket's path), and records what reaches the channel's owner.
@MainActor
private final class RealtimeProbe {
    let client = RealtimeClient()
    let channel: RealtimeChannel
    /// "joined" (`onJoined`) and "reconnected" (`onReconnected`), in order.
    private(set) var events: [String] = []
    private(set) var changes: [RealtimePostgresChange] = []
    private(set) var presence: [[RealtimePresenceMember]] = []

    init(topic: String = "realtime:coop:list") {
        channel = client.channel(topic: topic)
        client.onReconnected = { [unowned self] in self.events.append("reconnected") }
        channel.onJoined = { [unowned self] in self.events.append("joined") }
        channel.onPostgresChange = { [unowned self] in self.changes.append($0) }
        channel.onPresenceChange = { [unowned self] in self.presence.append($0) }
    }

    /// Sends the channel's join and returns its ref.
    func join() -> String {
        client.sendJoin(channel)
        return channel.joinRef
    }

    /// A frame on the channel's topic.
    func frame(_ event: String, ref: String? = nil, joinRef: String? = nil, payload: [String: Any] = [:]) {
        var frame: [String: Any] = ["topic": channel.topic, "event": event, "payload": payload]
        if let ref { frame["ref"] = ref }
        if let joinRef { frame["join_ref"] = joinRef }
        send(frame)
    }

    func send(_ frame: [String: Any]) {
        let data = (try? JSONSerialization.data(withJSONObject: frame)) ?? Data()
        client.receive(text: String(decoding: data, as: UTF8.self))
    }

    /// The server's answer to the join `ref`.
    func reply(_ status: String, to ref: String) {
        frame("phx_reply", ref: ref, joinRef: ref, payload: ["status": status, "response": [String: Any]()])
    }

    /// The latest presence report's members by `user_id`, with whether each is shopping.
    var members: [String: Bool] {
        Dictionary((presence.last ?? []).map { ($0.payload["user_id"] as? String ?? "?", $0.payload["shopping"] as? Bool ?? false) },
                   uniquingKeysWith: { first, _ in first })
    }
}

@MainActor
@Suite struct RealtimeFrameTests {
    private func meta(_ user: String, shopping: Bool = false, ref: String? = nil) -> [String: Any] {
        ["user_id": user, "name": user.capitalized, "shopping": shopping, "phx_ref": ref ?? "ref-\(user)"]
    }

    /// The first join's acknowledgement owes nothing; the one after a server close reports the gap
    /// (`onReconnected`, before `onJoined`) so the engine catches up. Replies to a superseded join, a repeat, or
    /// another push change nothing; a re-join with new bindings isn't a gap.
    @Test func joinOkReportsMissedChanges() throws {
        let probe = RealtimeProbe()
        let first = probe.join()
        #expect(first == "1" && !probe.channel.isJoined)
        probe.reply("ok", to: first)
        #expect(probe.channel.isJoined && probe.events == ["joined"])
        probe.reply("ok", to: first)
        probe.frame("phx_reply", ref: "99", payload: ["status": "ok"])
        #expect(probe.events == ["joined"])

        probe.frame("phx_close", ref: first, joinRef: first)
        #expect(!probe.channel.isJoined && probe.channel.rejoinTask != nil && probe.channel.rejoinAttempt == 1)
        let second = probe.join()   // what the retry sends
        #expect(second != first && probe.channel.rejoinTask == nil)
        probe.reply("ok", to: first)
        #expect(!probe.channel.isJoined)
        probe.reply("ok", to: second)
        #expect(probe.channel.isJoined && probe.channel.rejoinAttempt == 0)
        #expect(probe.events == ["joined", "reconnected", "joined"])

        let third = probe.join()
        probe.reply("ok", to: third)
        #expect(probe.events == ["joined", "reconnected", "joined", "joined"])
    }

    /// A refused join is retried on the backoff (1 s, then 2 s): one retry waits at a time, whatever else is
    /// refused meanwhile, and the join that's finally acknowledged reports the gap and resets the backoff.
    @Test func joinErrorSchedulesRejoin() throws {
        let probe = RealtimeProbe()
        let first = probe.join()
        probe.reply("error", to: first)
        #expect(!probe.channel.isJoined && probe.events.isEmpty)
        let retry = try #require(probe.channel.rejoinTask)
        #expect(probe.channel.rejoinAttempt == 1)
        probe.reply("error", to: first)
        probe.frame("phx_error", ref: first, joinRef: first)
        #expect(probe.channel.rejoinTask == retry && probe.channel.rejoinAttempt == 1)

        let second = probe.join()
        probe.reply("error", to: second)
        #expect(probe.channel.rejoinAttempt == 2 && probe.channel.rejoinTask != nil)
        // A close tagged with the superseded join can't un-join or delay the live one.
        let third = probe.join()
        probe.frame("phx_close", ref: second, joinRef: second)
        probe.reply("ok", to: third)
        #expect(probe.channel.isJoined && probe.channel.rejoinAttempt == 0 && probe.channel.rejoinTask == nil)
        #expect(probe.events == ["reconnected", "joined"])
    }

    /// A `postgres_changes` frame reaches the channel as a typed change: its kind, table, row and old row (a DELETE
    /// has no row). Frames the client can't read, of another topic or of a superseded join are dropped.
    @Test func postgresChangeIsDecoded() {
        let probe = RealtimeProbe()
        let ref = probe.join()
        probe.reply("ok", to: ref)
        let row: [String: Any] = ["id": "item-1", "list_id": "list", "name": "Milk", "quantity": 2, "is_checked": true,
                                  "notes": NSNull()]
        probe.frame("postgres_changes", joinRef: ref, payload: [
            "ids": [7], "data": ["schema": "public", "table": "list_items", "type": "UPDATE", "record": row,
                                 "old_record": ["id": "item-1"], "commit_timestamp": "2026-11-12T10:00:00Z"]])
        probe.frame("postgres_changes", payload: ["data": ["table": "list_items", "type": "DELETE",
                                                           "old_record": ["id": "item-2"]]])
        probe.frame("postgres_changes", payload: ["data": ["table": "list_items", "type": "TRUNCATE"]])
        probe.frame("postgres_changes", payload: ["data": ["type": "INSERT", "record": row]])
        probe.frame("postgres_changes", payload: [:])
        probe.frame("postgres_changes", joinRef: "0", payload: ["data": ["table": "list_items", "type": "INSERT", "record": row]])
        probe.send(["topic": "realtime:coop:other", "event": "postgres_changes",
                    "payload": ["data": ["table": "list_items", "type": "INSERT", "record": row]]])
        probe.client.receive(text: "not json")
        probe.client.receive(text: #"{"event":"postgres_changes","payload":{}}"#)

        #expect(probe.changes.count == 2)
        let update = probe.changes[0]
        #expect(update.kind == .update && update.table == "list_items")
        #expect(update.record["name"] as? String == "Milk" && update.record["quantity"] as? Int == 2
                && update.record["is_checked"] as? Bool == true && update.record["notes"] is NSNull)
        #expect(update.oldRecord as NSDictionary == ["id": "item-1"])
        let delete = probe.changes[1]
        #expect(delete.kind == .delete && delete.record.isEmpty && delete.oldRecord as NSDictionary == ["id": "item-2"])
    }

    /// `presence_state` sets who's here (each key's first meta), and `presence_diff` adds its joins and drops its
    /// leaves; every frame reports the members again. Entries without metas are skipped.
    @Test func presenceDiffAddsAndRemoves() {
        let probe = RealtimeProbe()
        let ref = probe.join()
        probe.reply("ok", to: ref)
        probe.frame("presence_state", payload: ["ann": ["metas": [meta("ann")]],
                                                "ben": ["metas": [meta("ben", shopping: true), meta("ben", ref: "ben-2")]],
                                                "bad": ["no": "metas"], "worse": "text"])
        #expect(probe.members == ["ann": false, "ben": true])
        #expect(probe.channel.presenceState["ben"]?.count == 2)

        probe.frame("presence_diff", payload: ["joins": ["cal": ["metas": [meta("cal", shopping: true)]]],
                                               "leaves": ["ann": ["metas": [meta("ann")]]]])
        #expect(probe.members == ["ben": true, "cal": true])
        probe.frame("presence_diff", payload: ["joins": [String: Any](), "leaves": ["dan": ["metas": [meta("dan")]]]])
        #expect(probe.members == ["ben": true, "cal": true] && probe.presence.count == 3)
        probe.frame("presence_state", payload: ["eve": ["metas": [meta("eve")]]])
        #expect(probe.members == ["eve": false] && Set(probe.channel.presenceState.keys) == ["eve"])

        let parsed = RealtimeClient.parsePresenceState(["a": ["metas": [["k": 1], ["k": 2]]], "b": ["metas": "x"], "c": 3])
        #expect(Array(parsed.keys) == ["a"] && parsed["a"]?.count == 2)
    }

    /// A heartbeat answered (its own ref) lets the next one go; one still unanswered at the next tick means a
    /// half-open socket: it's dropped and a reconnect scheduled, and the first join acknowledged afterwards
    /// reports the gap and resets the backoff. After `disconnect` a missed heartbeat reconnects nothing.
    @Test func missedHeartbeatReconnects() throws {
        let probe = RealtimeProbe()
        let ref = probe.join()
        probe.reply("ok", to: ref)
        #expect(probe.client.heartbeatTick())
        let beat = try #require(probe.client.pendingHeartbeatRef)
        probe.send(["topic": "phoenix", "event": "phx_reply", "ref": "999", "payload": ["status": "ok"]])
        #expect(probe.client.pendingHeartbeatRef == beat)
        probe.send(["topic": "phoenix", "event": "phx_reply", "ref": beat, "payload": ["status": "ok"]])
        #expect(probe.client.pendingHeartbeatRef == nil)
        #expect(probe.client.heartbeatTick())

        #expect(!probe.client.heartbeatTick())
        #expect(probe.client.awaitingRejoin && probe.client.reconnectTask != nil && probe.client.reconnectAttempt == 1)
        #expect(!probe.channel.isJoined && probe.client.pendingHeartbeatRef == nil && probe.events == ["joined"])
        let again = probe.join()
        probe.reply("ok", to: again)
        #expect(probe.events == ["joined", "reconnected", "joined"])
        #expect(!probe.client.awaitingRejoin && probe.client.reconnectAttempt == 0)

        let closed = RealtimeProbe()
        closed.client.disconnect()
        let sent = closed.client.heartbeatTick()
        let goesOn = closed.client.heartbeatTick()
        #expect(sent && !goesOn)
        #expect(!closed.client.awaitingRejoin && closed.client.reconnectTask == nil && closed.client.reconnectAttempt == 0)
    }
}

@MainActor
@Suite struct HouseholdCurrentUserTests {
    private func makeContext() throws -> (ModelContainer, ModelContext) {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: HouseholdMember.self, Receipt.self, configurations: config)
        return (container, ModelContext(container))
    }

    private func currentUsers(in context: ModelContext) throws -> [HouseholdMember] {
        try context.fetch(FetchDescriptor<HouseholdMember>()).filter(\.isCurrentUser)
    }

    @Test func insertsYouOnlyWhenNoneExists() throws {
        let (_, context) = try makeContext()
        context.insert(HouseholdMember(name: "Sam"))
        try HouseholdMember.ensureSingleCurrentUser(in: context)
        try HouseholdMember.ensureSingleCurrentUser(in: context)
        try context.save()

        let you = try currentUsers(in: context)
        #expect(you.count == 1)
        #expect(you.first?.name == "You")
        #expect(try context.fetchCount(FetchDescriptor<HouseholdMember>()) == 2)
    }

    @Test func keepsOldestCurrentUserAndMovesDuplicateReceiptsToIt() throws {
        let (_, context) = try makeContext()
        let oldest = HouseholdMember(name: "Xav", isCurrentUser: true, createdAt: Date(timeIntervalSince1970: 100))
        let newer = HouseholdMember(name: "You", isCurrentUser: true, createdAt: Date(timeIntervalSince1970: 200))
        let newest = HouseholdMember(name: "You", isCurrentUser: true, createdAt: Date(timeIntervalSince1970: 300))
        let partner = HouseholdMember(name: "Sam", createdAt: Date(timeIntervalSince1970: 50))
        for member in [newest, partner, newer, oldest] { context.insert(member) }
        let fromNewer = Receipt(storeName: "Tesco", total: 12, householdMemberId: newer.id)
        let fromPartner = Receipt(storeName: "Aldi", total: 8, householdMemberId: partner.id)
        let unassigned = Receipt(storeName: "Lidl", total: 5)
        for receipt in [fromNewer, fromPartner, unassigned] { context.insert(receipt) }

        try HouseholdMember.ensureSingleCurrentUser(in: context)
        try context.save()

        let remaining = try context.fetch(FetchDescriptor<HouseholdMember>())
        #expect(Set(remaining.map(\.id)) == [oldest.id, partner.id])
        #expect(fromNewer.householdMemberId == oldest.id)
        #expect(fromPartner.householdMemberId == partner.id)
        #expect(unassigned.householdMemberId == nil)
    }

    @Test func equalCreationDatesKeepTheSameSurvivorRegardlessOfInsertOrder() throws {
        let created = Date(timeIntervalSince1970: 100)
        let lowID = try #require(UUID(uuidString: "00000000-0000-0000-0000-00000000000A"))
        let highID = try #require(UUID(uuidString: "00000000-0000-0000-0000-00000000000B"))

        for order in [[lowID, highID], [highID, lowID]] {
            let (_, context) = try makeContext()
            for id in order {
                let member = HouseholdMember(name: "You", isCurrentUser: true, createdAt: created)
                member.id = id
                context.insert(member)
            }
            try HouseholdMember.ensureSingleCurrentUser(in: context)
            try context.save()
            #expect(try currentUsers(in: context).map(\.id) == [lowID])
        }
    }
}
