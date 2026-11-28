//
//  SharedOutboxTests.swift
//  ClearlistTests
//
//  What the bill and vote stores keep on disk and how their outboxes send (holiday plan M7 §7.1, §7.3; M9c §A4.3,
//  §A4.5), pinned before the two stores share their file and sending code (the B2 simplification): every file's
//  envelope and path, the scope and version a file is read back under, files in today's format read by a fresh store
//  and sent as they were queued, the backoff, the 401's one refresh and one retry, `suspend` and `settle`. (The files'
//  protection class, until first unlock, isn't checked: the simulator doesn't report it.)
//
//  Key order: Swift seeds each dictionary's order per instance, so two writes of one envelope list its keys in
//  different orders, and every reader is indifferent to it. A file is compared as JSON (sorted keys) and by the text
//  the envelope's values make (`"v":1`, the scope, the ids); with SWIFT_DETERMINISTIC_HASHING=1 in the test host's
//  environment (`TEST_RUNNER_SWIFT_DETERMINISTIC_HASHING=1` for xcodebuild) the order is fixed and the outboxes and
//  the dismissed file are also compared byte for byte with the envelope built as the store builds it.
//

import Foundation
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
private let unit = BillMath.partsPerUnit
private let samUser = "00000000-0000-4000-8000-00000000005a"

/// Whether this process orders dictionaries the same way every time (then a file's bytes can be compared).
private var deterministicHashing: Bool { ProcessInfo.processInfo.environment["SWIFT_DETERMINISTIC_HASHING"] != nil }

/// A JSON value with its keys sorted: two values are the same JSON exactly when these match.
private func canonical(_ value: Any) throws -> String {
    String(decoding: try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys, .fragmentsAllowed]), as: UTF8.self)
}

/// A file's text and its top-level object.
private func file(_ url: URL) throws -> (text: String, object: [String: Any]) {
    let data = try Data(contentsOf: url)
    return (String(decoding: data, as: UTF8.self), try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any]))
}

private func exists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }

private func write(_ text: String, to url: URL) throws {
    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    try Data(text.utf8).write(to: url)
}

private func stub(_ status: Int, _ json: Any) -> (Data, URLResponse) {
    ((try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8),
     HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

private func summary(_ requests: [BillServer.Request]) -> [String] {
    requests.map { "\($0.method) \($0.path.replacingOccurrences(of: "/rest/v1/", with: ""))" }
}

/// Holds requests until the test lets them go (a reply under way).
@MainActor private final class RequestGate {
    private var held: [CheckedContinuation<Void, Never>] = []
    var isHolding: Bool { !held.isEmpty }
    func hold() async { await withCheckedContinuation { held.append($0) } }
    func release() {
        let waiting = held
        held = []
        for continuation in waiting { continuation.resume() }
    }
    func untilHolding() async { for _ in 0..<10_000 where held.isEmpty { await Task.yield() } }
}

/// A store's sleep that waits until it's woken (go on) or its task is cancelled (stop), recording its seconds.
@MainActor private final class ParkedSleep {
    private(set) var delays: [Double] = []
    private var parked: [UUID: CheckedContinuation<Bool, Never>] = [:]
    var waiting: Int { parked.count }

    func sleep(_ seconds: Double) async -> Bool {
        delays.append(seconds)
        let id = UUID()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
                if Task.isCancelled { continuation.resume(returning: false) } else { parked[id] = continuation }
            }
        } onCancel: {
            Task { @MainActor in self.finish(id, false) }
        }
    }

    func wakeAll() { for id in Array(parked.keys) { finish(id, true) } }
    private func finish(_ id: UUID, _ goOn: Bool) { parked.removeValue(forKey: id)?.resume(returning: goOn) }
    func untilParked() async { for _ in 0..<10_000 where parked.isEmpty { await Task.yield() } }
}

/// The Keychain item a session refresh writes (`supabaseSession`), put back as it was after the test.
@MainActor private func keepingTheStoredSession(_ body: @MainActor () async throws -> Void) async rethrows {
    let account = "supabaseSession"
    let stored = KeychainService.get(account: account)
    defer { KeychainService.set(stored, forAccount: account) }
    try await body()
}

/// The token endpoint's reply: a fresh session for `user`.
private func refreshed(_ user: String, token: String) -> (Data, URLResponse) {
    stub(200, ["access_token": token, "refresh_token": "refresh-\(token)", "expires_in": 3600, "token_type": "bearer",
               "user": ["id": user]])
}

@MainActor
@Suite(.serialized) struct SharedOutboxTests {
    // MARK: Files: envelopes and paths

    @Test func billFilesKeepTheirEnvelopesAndPaths() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list, merchant: "Fish/Chips")
        await device.bills.refresh(listIDs: [list])
        let pulledAt = Int(device.clock.now.timeIntervalSince1970)   // the backoff below moves the clock on
        device.server.offline = true
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: try #require(device.bills.myParticipantID(in: bill)),
                                  bill: bill.id)
        var edited = try #require(device.bills.bill(id: bill.id))
        edited.merchant = "Fish/Chips & Co"
        try device.bills.update(bill: edited)
        await device.bills.settle()
        let dismissed = [UUID(), UUID()]
        device.bills.dismissDeclined(dismissed)

        // The outbox: Application Support/bill-outbox.json, `{"v":1,"scope":"<user>","ops":[…]}`, compact.
        let outbox = try file(device.outboxURL)
        #expect(Set(outbox.object.keys) == ["v", "scope", "ops"])
        #expect(outbox.text.hasPrefix("{") && !outbox.text.contains("\n") && !outbox.text.contains("\": "))
        #expect(outbox.text.contains("\"v\":1") && outbox.text.contains("\"scope\":\"\(device.me)\""))
        #expect(outbox.text.contains(#"Fish\/Chips & Co"#), "Slashes escaped, as JSONSerialization writes them by default")
        let ops = device.bills.outbox.map(\.json)
        #expect(ops.count == 2)
        #expect(try canonical(outbox.object) == canonical(["v": 1, "scope": device.me, "ops": ops] as [String: Any]))
        if deterministicHashing {
            #expect(try Data(contentsOf: device.outboxURL) == JSONSerialization.data(withJSONObject: ["v": 1, "scope": device.me,
                                                                                                         "ops": device.bills.outbox.map(\.json)]))
        }

        // The cache: Caches/bills/<list>.json, `{"v":1,"scope","fetchedAt","rows":{table: [row]}}`, the server's rows.
        let cacheURL = device.cacheDirectory.appendingPathComponent("\(lower(list)).json")
        let cache = try file(cacheURL)
        #expect(Set(cache.object.keys) == ["v", "scope", "fetchedAt", "rows"])
        #expect(cache.text.contains("\"v\":1") && cache.text.contains("\"scope\":\"\(device.me)\"")
                && cache.text.contains("\"fetchedAt\":\(pulledAt)"))
        #expect(cache.text.contains(#""merchant":"Fish\/Chips""#) && !cache.text.contains("\n"))
        let rows = try #require(cache.object["rows"] as? [String: Any])
        #expect(Set(rows.keys) == Set(BillTables.names))
        for table in BillTables.names {
            let held = try #require(rows[table] as? [[String: Any]])
            let server = device.server.rows(table).filter { ($0["list_id"] as? String) == lower(list) }
            #expect(try Set(held.map(canonical)) == Set(server.map(canonical)), "\(table): the server's rows as they came")
            let keys = held.compactMap { BillTables.key(table: table, row: $0) }
            #expect(keys == keys.sorted(), "\(table): in key order")
        }

        // The dismissed payments: Application Support/bill-dismissed.json beside the outbox, `{"v":1,"scope","ids":[…]}`, sorted.
        let dismissedURL = device.outboxURL.deletingLastPathComponent().appendingPathComponent("bill-dismissed.json")
        let sorted = dismissed.map(lower).sorted()
        let declined = try file(dismissedURL)
        #expect(Set(declined.object.keys) == ["v", "scope", "ids"])
        #expect(declined.text.contains("\"ids\":[\"\(sorted[0])\",\"\(sorted[1])\"]") && declined.text.contains("\"v\":1"))
        #expect(try canonical(declined.object) == canonical(["v": 1, "scope": device.me, "ids": sorted] as [String: Any]))
        if deterministicHashing {
            #expect(try Data(contentsOf: dismissedURL) == JSONSerialization.data(withJSONObject: ["v": 1, "scope": device.me, "ids": sorted]))
        }
        // Dismissing what's already dismissed writes nothing.
        try FileManager.default.removeItem(at: dismissedURL)
        device.bills.dismissDeclined([dismissed[1]])
        #expect(!exists(dismissedURL))
    }

    @Test func voteFilesKeepTheirEnvelopesAndPaths() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID(), other = UUID()
        device.server.put(item: plan, list: stop, user: samUser, voted: true)
        device.server.put(item: other, list: stop, user: samUser, voted: false)
        await device.votes.refresh(listIDs: [stop])
        let pulledAt = Int(device.clock.now.timeIntervalSince1970)   // the backoff below moves the clock on
        device.server.offline = true
        device.votes.setVote(true, itemID: plan, listID: stop)
        device.votes.setVote(true, itemID: other, listID: stop)
        await device.votes.settle()

        // The outbox: Application Support/vote-outbox.json, `{"v":1,"scope":"<user>","ops":[…]}`.
        let outbox = try file(device.outboxURL)
        #expect(Set(outbox.object.keys) == ["v", "scope", "ops"])
        #expect(outbox.text.contains("\"v\":1") && outbox.text.contains("\"scope\":\"\(device.me)\"") && !outbox.text.contains("\n"))
        #expect(try canonical(outbox.object) == canonical(["v": 1, "scope": device.me, "ops": device.votes.outbox.map(\.json)] as [String: Any]))
        if deterministicHashing {
            #expect(try Data(contentsOf: device.outboxURL) == JSONSerialization.data(withJSONObject: ["v": 1, "scope": device.me,
                                                                                                         "ops": device.votes.outbox.map(\.json)]))
        }

        // The cache: Caches/votes/<list>.json, `{"v":1,"scope","fetchedAt","rows":[row]}`, the rows in "<item>|<user>" order.
        let cache = try file(device.cacheFile(stop))
        #expect(Set(cache.object.keys) == ["v", "scope", "fetchedAt", "rows"])
        #expect(cache.text.contains("\"v\":1") && cache.text.contains("\"scope\":\"\(device.me)\"")
                && cache.text.contains("\"fetchedAt\":\(pulledAt)"))
        let rows = try #require(cache.object["rows"] as? [[String: Any]])
        let keys = rows.compactMap(VoteWire.key)
        #expect(keys.count == 2 && keys == keys.sorted())
        let server = [try #require(device.server.row(item: plan, user: samUser)), try #require(device.server.row(item: other, user: samUser))]
        #expect(try Set(rows.map(canonical)) == Set(server.map(canonical)))
    }

    // MARK: Files: read back under their scope and version

    /// What a fresh store reads: version 1 of this account's file. `v` is read as `BillWire.int64` reads integers (a
    /// whole number or digits, never a boolean).
    @Test func filesAreReadBackOnlyAsVersionOneOfThisAccount() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let list = UUID(), bill = UUID(), declined = UUID()
        let op = #"{"id":"\#(lower(UUID()))","kind":"notify","table":"bills","rowID":"\#(lower(bill))","listID":"\#(lower(list))","billID":"\#(lower(bill))","body":{},"attempts":0}"#
        let dismissedURL = device.outboxURL.deletingLastPathComponent().appendingPathComponent("bill-dismissed.json")
        let votes = VoteDevice()
        defer { votes.remove() }
        let vote = #"{"id":"\#(lower(UUID()))","listID":"\#(lower(list))","itemID":"\#(lower(UUID()))","voted":true}"#
        for (envelope, read) in [(#""v":1,"scope":"\#(device.me)""#, true), (#""scope":"\#(device.me)","v":"1""#, true),
                                 (#""v":2,"scope":"\#(device.me)""#, false), (#""v":true,"scope":"\#(device.me)""#, false),
                                 (#""scope":"\#(device.me)""#, false), (#""v":1,"scope":"someone-else""#, false),
                                 (#""v":1""#, false)] {
            try write(#"{\#(envelope),"ops":[\#(op)]}"#, to: device.outboxURL)
            try write(#"{"ids":["\#(lower(declined))"],\#(envelope)}"#, to: dismissedURL)
            device.restart()
            #expect(device.bills.outbox.count == (read ? 1 : 0), "\(envelope)")
            #expect(device.bills.dismissedDeclined == (read ? [declined] : []), "\(envelope)")
            let voteEnvelope = envelope.replacingOccurrences(of: device.me, with: votes.me)
            try write(#"{"ops":[\#(vote)],\#(voteEnvelope)}"#, to: votes.outboxURL)
            votes.restart()
            #expect(votes.votes.outbox.count == (read ? 1 : 0), "\(voteEnvelope)")
        }
        // An unreadable file is no outbox.
        try write("{\"v\":1,\"scope\":\"\(device.me)\",\"ops\":[", to: device.outboxURL)
        device.restart()
        #expect(device.bills.outbox.isEmpty)
    }

    /// Signed out (the "guest" scope), nothing is written, and an outbox or dismissed file marked "guest" isn't read. The
    /// bills cache's reader checks only that the file is version 1 of the current scope, so a "guest" cache would be
    /// read; none is ever written.
    @Test func theGuestScopeWritesNothingAndReadsOnlyABillsCache() async throws {
        let device = BillDevice(server: BillServer(userID: "guest"))
        defer { device.remove() }
        let list = UUID(), bill = UUID(), declined = UUID()
        let op = #"{"id":"\#(lower(UUID()))","kind":"notify","table":"bills","rowID":"\#(lower(bill))","listID":"\#(lower(list))","billID":"\#(lower(bill))","body":{},"attempts":0}"#
        let dismissedURL = device.outboxURL.deletingLastPathComponent().appendingPathComponent("bill-dismissed.json")
        let cacheURL = device.cacheDirectory.appendingPathComponent("\(lower(list)).json")
        let row = #"{"id":"\#(lower(bill))","list_id":"\#(lower(list))","merchant":"Dishoom","currency":"GBP","status":"open","mode":"one_paid","source":"manual","created_by":"guest","updated_at":"2026-11-12T10:00:01.123456+00:00","deleted_at":null}"#
        try write(#"{"v":1,"scope":"guest","ops":[\#(op)]}"#, to: device.outboxURL)
        try write(#"{"v":1,"scope":"guest","ids":["\#(lower(declined))"]}"#, to: dismissedURL)
        try write(#"{"v":1,"scope":"guest","fetchedAt":1794480000,"rows":{"bills":[\#(row)]}}"#, to: cacheURL)
        device.restart()
        #expect(device.bills.outbox.isEmpty && device.bills.dismissedDeclined.isEmpty)
        await device.start()
        #expect(device.bills.isAvailable == true)
        device.server.offline = true
        device.bills.open(listID: list)
        await device.bills.settle()
        #expect(device.bills.bill(id: bill)?.merchant == "Dishoom", "Read: the cache's reader has no guest rule")

        for url in [device.outboxURL, dismissedURL, device.cacheDirectory] { try FileManager.default.removeItem(at: url) }
        device.bills.dismissDeclined([declined])
        var draft = BillDraft(currency: "GBP", source: .manual)
        draft.lines = [BillDraft.Line(name: "Dal", quantity: 1, totalMinor: 895)]
        try device.bills.create(draft: draft, listID: list, people: [.me], payer: .me, mode: .onePaid)
        await device.bills.settle()
        #expect(!device.bills.outbox.isEmpty && device.bills.dismissedDeclined == [declined])
        device.server.offline = false
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.hasPulled(listID: list))
        #expect(!exists(device.outboxURL) && !exists(dismissedURL) && !exists(device.cacheDirectory), "Nothing written for a guest")

        let votes = VoteDevice(server: VoteServer(userID: "guest"))
        defer { votes.remove() }
        let stop = UUID(), plan = UUID()
        let vote = #"{"id":"\#(lower(UUID()))","listID":"\#(lower(stop))","itemID":"\#(lower(plan))","voted":true}"#
        let voteRow = #"{"id":"\#(lower(UUID()))","item_id":"\#(lower(plan))","list_id":"\#(lower(stop))","user_id":"\#(samUser)","voted":true,"updated_at":"2026-11-13T07:00:01.123456+00:00"}"#
        try write(#"{"v":1,"scope":"guest","ops":[\#(vote)]}"#, to: votes.outboxURL)
        try write(#"{"v":1,"scope":"guest","fetchedAt":1794480000,"rows":[\#(voteRow)]}"#, to: votes.cacheFile(stop))
        votes.server.offline = true
        votes.restart()
        votes.votes.open(listIDs: [stop])
        await votes.votes.settle()
        #expect(votes.votes.outbox.isEmpty && votes.votes.tallies(listID: stop).isEmpty, "Neither is read for a guest")
        for url in [votes.outboxURL, votes.cacheDirectory] { try FileManager.default.removeItem(at: url) }
        votes.server.offline = false
        await votes.start()
        #expect(votes.votes.isAvailable == true)
        votes.server.offline = true
        votes.votes.setVote(true, itemID: plan, listID: stop)
        await votes.votes.settle()
        #expect(votes.votes.outbox.count == 1)
        votes.server.offline = false
        votes.server.put(item: plan, list: stop, user: samUser, voted: true)
        await votes.votes.refresh(listIDs: [stop])
        #expect(!votes.votes.heldRows(listID: stop).isEmpty, "Pulled")
        #expect(!exists(votes.outboxURL) && !exists(votes.cacheDirectory), "Nothing written for a guest")
    }

    // MARK: Files in today's format, read by a fresh store

    /// An outbox, a dismissed file and a cache as this build writes them (any key order: see the header), read by a
    /// fresh store, which then sends each queued op as it was queued, in order.
    @Test func aBillOutboxWrittenBeforeIsReadAndSentAsQueued() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let me = device.me
        let list = UUID(), bill = UUID(), mine = UUID(), jo = UUID(), dal = UUID(), declined = [UUID(), UUID()]
        let ids = (0..<6).map { _ in lower(UUID()) }
        let (l, b, m, j, d) = (lower(list), lower(bill), lower(mine), lower(jo), lower(dal))
        let billRow = #"{"id":"\#(b)","list_id":"\#(l)","source":"manual","mode":"one_paid","currency":"GBP","status":"open","service_minor":0,"service_split":"pro_rata","tip_minor":0,"tip_split":"pro_rata","tax_minor":0,"tax_split":"pro_rata","discount_minor":0,"discount_split":"pro_rata","merchant":"Fish\/Chips"}"#
        let people = #"[{"id":"\#(m)","bill_id":"\#(b)","position":0,"user_id":"\#(me)"},{"name":"Jo","bill_id":"\#(b)","id":"\#(j)","position":1}]"#
        let lines = #"[{"id":"\#(d)","bill_id":"\#(b)","name":"Dal","quantity":1,"total_minor":895,"position":0}]"#
        let text = """
        {"scope":"\(me)","ops":[\
        {"kind":"insert","table":"bills","rowID":"\(b)","listID":"\(l)","billID":"\(b)","body":\(billRow),"attempts":1,"id":"\(ids[0])"},\
        {"id":"\(ids[1])","kind":"insertMany","table":"bill_participants","rowID":"\(m)","listID":"\(l)","billID":"\(b)","body":\(people),"attempts":0},\
        {"id":"\(ids[2])","attempts":0,"kind":"insertMany","table":"bill_lines","rowID":"\(d)","listID":"\(l)","billID":"\(b)","body":\(lines)},\
        {"id":"\(ids[3])","kind":"patch","table":"bills","rowID":"\(b)","listID":"\(l)","billID":"\(b)","body":{"payer_participant_id":"\(m)"},"attempts":0},\
        {"id":"\(ids[4])","kind":"claim","table":"bill_claims","rowID":"\(d):\(m)","listID":"\(l)","billID":"\(b)","body":{"line_id":"\(d)","participant_id":"\(m)","parts":\(unit)},"attempts":0},\
        {"id":"\(ids[5])","kind":"notify","table":"bills","rowID":"\(b)","listID":"\(l)","billID":"\(b)","body":{},"attempts":1,"notBefore":1794479000}\
        ],"v":1}
        """
        try write(text, to: device.outboxURL)
        let dismissedURL = device.outboxURL.deletingLastPathComponent().appendingPathComponent("bill-dismissed.json")
        try write(#"{"ids":["\#(lower(declined[1]))","\#(lower(declined[0]))"],"v":1,"scope":"\#(me)"}"#, to: dismissedURL)
        device.restart()

        let outbox = device.bills.outbox
        #expect(outbox.map(\.id) == ids.compactMap(UUID.init(uuidString:)))
        #expect(outbox.map { "\($0.kind.rawValue) \($0.table) \($0.rowID)" } == [
            "insert bills \(b)", "insertMany bill_participants \(m)", "insertMany bill_lines \(d)", "patch bills \(b)",
            "claim bill_claims \(d):\(m)", "notify bills \(b)",
        ])
        #expect(outbox.allSatisfy { $0.listID == list && $0.billID == bill && !$0.byGroup })
        #expect(outbox.map(\.attempts) == [1, 0, 0, 0, 0, 1] && outbox.map(\.notBefore) == [nil, nil, nil, nil, nil, Date(timeIntervalSince1970: 1_794_479_000)])
        #expect(device.bills.dismissedDeclined == Set(declined))

        await device.start()
        await device.bills.settle()
        let writes = device.server.writes
        #expect(summary(writes) == ["POST bills", "POST bill_participants", "POST bill_participants", "POST bill_lines", "PATCH bills",
                                    "POST bill_claims", "POST /functions/v1/list-notify"])
        func json(_ text: String) throws -> Any { try JSONSerialization.jsonObject(with: Data(text.utf8)) }
        #expect(try canonical(writes[0].body ?? NSNull()) == canonical(json(billRow)))
        let sentPeople = try [writes[1].body, writes[2].body].flatMap { try #require($0 as? [[String: Any]]) }
        #expect(try Set(sentPeople.map(canonical)) == Set(try #require(json(people) as? [[String: Any]]).map(canonical)))
        #expect(try canonical(writes[3].body ?? NSNull()) == canonical(json(lines)))
        #expect(writes[4].query == "id=eq.\(b)" && (writes[4].body as? NSDictionary) == ["payer_participant_id": m])
        #expect((writes[5].body as? NSDictionary) == ["line_id": d, "participant_id": m, "parts": unit])
        #expect((writes[6].body as? NSDictionary) == ["listId": l, "kind": "bill", "billId": b])
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)
        let shown = try #require(device.bills.bill(id: bill))
        #expect(shown.merchant == "Fish/Chips" && shown.participants.count == 2 && shown.parts(of: mine, line: dal) == unit)
    }

    /// The ops this build reads beside the ones above: an answer, a payment taken back by its group, attempts as digits;
    /// an op it can't read is skipped and the rest kept.
    @Test func aBillOutboxsOtherOpsReadBackAndAnUnreadableOneIsSkipped() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let me = device.me
        let list = UUID(), settlement = UUID(), group = UUID()
        let (l, s, g) = (lower(list), lower(settlement), lower(group))
        let text = """
        {"v":1,"scope":"\(me)","ops":[\
        {"id":"\(lower(UUID()))","kind":"answer","table":"bill_settlements","rowID":"\(s)","listID":"\(l)","billID":null,"body":{"settlementID":"\(s)","confirm":true},"attempts":"3"},\
        {"id":"\(lower(UUID()))","kind":"teleport","table":"bills","rowID":"\(s)","listID":"\(l)","body":{},"attempts":0},\
        {"id":"\(lower(UUID()))","kind":"patch","table":"bill_settlements","rowID":"\(g)","listID":"\(l)","billID":null,"body":{"deleted_at":null},"attempts":0,"byGroup":true},\
        {"id":"\(lower(UUID()))","kind":"patch","table":"bills","rowID":"\(s)","listID":"\(l)","body":"not a row","attempts":0}\
        ]}
        """
        try write(text, to: device.outboxURL)
        device.restart()
        let outbox = device.bills.outbox
        #expect(outbox.map { "\($0.kind.rawValue) \($0.table) \($0.rowID)" } == ["answer bill_settlements \(s)", "patch bill_settlements \(g)"])
        #expect(outbox.map(\.attempts) == [3, 0] && outbox.map(\.byGroup) == [false, true] && outbox.allSatisfy { $0.billID == nil })
        #expect((outbox[0].body as? NSDictionary) == ["settlementID": s, "confirm": true])
        #expect((outbox[1].body as? [String: Any])?["deleted_at"] is NSNull)
    }

    @Test func aBillCacheWrittenBeforeShowsOffline() async throws {
        let online = BillDevice()
        defer { online.remove() }
        await online.start()
        let list = UUID()
        let bill = try await online.createBill(on: list, merchant: "Dishoom")
        // The server's rows, written as a file this build reads (sorted keys: any order is one it writes).
        var rows: [String: Any] = [:]
        for table in BillTables.names { rows[table] = online.server.rows(table).filter { ($0["list_id"] as? String) == lower(list) } }
        let device = BillDevice()
        defer { device.remove() }
        let object: [String: Any] = ["v": 1, "scope": device.me, "fetchedAt": 1_794_480_000, "rows": rows]
        try write(String(decoding: try JSONSerialization.data(withJSONObject: object, options: .sortedKeys), as: UTF8.self),
                  to: device.cacheDirectory.appendingPathComponent("\(lower(list)).json"))
        device.server.offline = true
        device.restart()
        device.bills.open(listID: list)
        await device.bills.settle()
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.merchant == "Dishoom" && shown.lines.map(\.name) == ["Peroni", "Dal"] && shown.participants.count == 3)
        #expect(shown.lines.map(\.totalMinor) == [1650, 895])
    }

    @Test func aVoteOutboxAndCacheWrittenBeforeAreReadAndSentAsQueued() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        let stop = UUID(), first = UUID(), second = UUID(), ids = [UUID(), UUID()]
        let (s, a, b) = (lower(stop), lower(first), lower(second))
        try write(#"{"ops":[{"voted":true,"itemID":"\#(a)","listID":"\#(s)","id":"\#(lower(ids[0]))"},{"id":"\#(lower(ids[1]))","listID":"\#(s)","itemID":"\#(b)","voted":false}],"scope":"\#(device.me)","v":1}"#,
                  to: device.outboxURL)
        let samRow = #"{"updated_at":"2026-11-13T07:00:01.123456+00:00","voted":true,"user_id":"\#(samUser)","list_id":"\#(s)","item_id":"\#(b)","id":"\#(lower(UUID()))"}"#
        let myRow = #"{"id":"\#(lower(UUID()))","item_id":"\#(b)","list_id":"\#(s)","user_id":"\#(device.me)","voted":true,"updated_at":"2026-11-13T07:00:02.123456+00:00"}"#
        try write(#"{"rows":[\#(samRow),\#(myRow)],"fetchedAt":1794480000,"scope":"\#(device.me)","v":1}"#, to: device.cacheFile(stop))
        device.server.offline = true
        device.restart()
        #expect(device.votes.outbox.map(\.id) == ids && device.votes.outbox.map(\.itemID) == [first, second])
        #expect(device.votes.outbox.map(\.voted) == [true, false] && device.votes.outbox.allSatisfy { $0.listID == stop })
        device.votes.open(listIDs: [stop])
        await device.votes.settle()
        #expect(device.votes.showsVotes(listID: stop))
        #expect(device.tally(first, stop) == VoteTally(count: 1, mine: true) && device.tally(second, stop) == VoteTally(count: 1, mine: false),
                "The cache's rows with the unsent votes on top")

        device.server.offline = false
        device.server.clearLog()
        await device.start()
        await device.votes.flush()
        await device.votes.settle()
        let expected: [NSDictionary] = [["p_list": s, "p_item": a, "p_voted": true], ["p_list": s, "p_item": b, "p_voted": false]]
        #expect(device.server.votes.compactMap { $0.body as? NSDictionary } == expected)
        #expect(device.votes.outbox.isEmpty)
    }

    // MARK: Sending: backoff

    @Test func billNetworkErrorsBackOffAndASuccessStartsAgainAtOneSecond() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let server = device.server
        let failures = TestBox([0, 408, 425, 429, 500, 503, 502])   // 0: no connection
        server.intercept = { request in
            guard request.url?.path == "/rest/v1/bill_claims", !failures.value.isEmpty else { return nil }
            let status = failures.value.removeFirst()
            if status == 0 { throw URLError(.notConnectedToInternet) }
            return stub(status, ["message": "try later"])
        }
        device.clock.retries = true
        server.clearLog()
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        // A retry isn't one of the launched tasks `settle` waits for: wait for the outbox.
        for _ in 0..<2_000 where !device.bills.outbox.isEmpty {
            await Task.yield()
            await device.bills.settle()
        }
        #expect(device.clock.delays == [1, 2, 4, 8, 16, 30, 30], "Backs off, then every 30 s")
        #expect(summary(server.writes) == Array(repeating: "POST bill_claims", count: 8) && device.bills.outbox.isEmpty)
        #expect(server.row("bill_claims", "\(lower(bill.lines[0].id)):\(lower(me))")?["parts"] as? Int64 == unit, "Landed")

        // Accepted: the next trouble starts again at a second.
        device.clock.retries = false
        server.offline = true
        try device.bills.setClaim(parts: 0, line: bill.lines[0].id, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(device.clock.delays.count == 8 && device.clock.delays.last == 1)
    }

    @Test func voteSuccessStartsTheBackoffAgainAtOneSecond() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        device.server.offline = true
        device.votes.setVote(true, itemID: plan, listID: stop)
        await device.votes.settle()
        device.votes.setVote(true, itemID: UUID(), listID: stop)
        await device.votes.settle()
        #expect(device.clock.delays == [1, 2])
        device.server.offline = false
        await device.votes.flush()
        await device.votes.settle()
        #expect(device.votes.outbox.isEmpty)
        device.server.offline = true
        device.votes.setVote(false, itemID: plan, listID: stop)
        await device.votes.settle()
        #expect(device.clock.delays == [1, 2, 1])
    }

    // MARK: Sending: a 401 refreshes the session once and sends again

    @Test func aBill401RefreshesTheSessionOnceAndSendsAgain() async throws {
        try await keepingTheStoredSession {
            let device = BillDevice()
            defer { device.remove() }
            await device.start()
            let bill = try await device.createBill(on: UUID())
            let me = try #require(device.bills.myParticipantID(in: bill))
            let server = device.server
            let user = device.me
            let claims = TestBox<[Int]>([])        // the claim endpoint's replies before the server's
            let refreshes = TestBox<[Int]>([])     // the token endpoint's: 200 is a fresh session
            let issued = TestBox(0)
            let bearers = TestBox<[String]>([])
            server.intercept = { request in
                switch request.url?.path {
                case "/auth/v1/token":
                    let status = refreshes.value.isEmpty ? 500 : refreshes.value.removeFirst()
                    guard status == 200 else { return stub(status, ["error": "unavailable"]) }
                    issued.value += 1
                    return refreshed(user, token: "token-\(issued.value)")
                case "/rest/v1/bill_claims":
                    bearers.value.append(request.value(forHTTPHeaderField: "Authorization") ?? "")
                    return claims.value.isEmpty ? nil : stub(claims.value.removeFirst(), ["message": "JWT expired"])
                default:
                    return nil
                }
            }

            // The refresh fails: nothing is sent again; network trouble, so it backs off and the op waits.
            claims.value = [401]
            refreshes.value = [500]
            server.clearLog()
            try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
            await device.bills.settle()
            #expect(summary(server.writes) == ["POST bill_claims", "POST /auth/v1/token"])
            let refresh = try #require(server.writes.last)
            #expect(refresh.query == "grant_type=refresh_token" && (refresh.body as? NSDictionary) == ["refresh_token": "refresh"])
            #expect(device.bills.outbox.count == 1 && device.clock.delays == [1] && device.bills.lastError == nil)

            // Refreshed, and refused again: sent twice, once refreshed; still waiting, backing off further.
            claims.value = [401, 401]
            refreshes.value = [200]
            server.clearLog()
            bearers.value = []
            await device.bills.flush()
            await device.bills.settle()
            #expect(summary(server.writes) == ["POST bill_claims", "POST /auth/v1/token", "POST bill_claims"])
            #expect(bearers.value == ["Bearer token", "Bearer token-1"])
            #expect(device.bills.outbox.count == 1 && device.clock.delays == [1, 2])

            // Refreshed and sent again: the same request with the new token, accepted.
            claims.value = [401]
            refreshes.value = [200]
            server.clearLog()
            bearers.value = []
            await device.bills.flush()
            await device.bills.settle()
            let writes = server.writes
            #expect(summary(writes) == ["POST bill_claims", "POST /auth/v1/token", "POST bill_claims"])
            #expect((writes[1].body as? NSDictionary) == ["refresh_token": "refresh-token-1"])
            #expect(bearers.value == ["Bearer token-1", "Bearer token-2"])
            #expect(writes[0].query == writes[2].query && writes[0].prefer == writes[2].prefer
                    && writes[0].prefer == "resolution=merge-duplicates,return=representation")
            #expect(try canonical(writes[0].body ?? NSNull()) == canonical(writes[2].body ?? NSNull()))
            #expect(device.bills.outbox.isEmpty && device.clock.delays == [1, 2] && device.bills.lastError == nil)
            #expect(device.bills.bill(id: bill.id)?.parts(of: me, line: bill.lines[0].id) == unit)
        }
    }

    @Test func aVote401RefreshesTheSessionOnceAndSendsAgain() async throws {
        try await keepingTheStoredSession {
            let device = VoteDevice()
            defer { device.remove() }
            await device.start()
            let stop = UUID(), plan = UUID()
            let server = device.server
            let user = device.me
            let votes = TestBox<[Int]>([])
            let refreshes = TestBox<[Int]>([])
            let issued = TestBox(0)
            let bearers = TestBox<[String]>([])
            server.intercept = { request in
                switch request.url?.path {
                case "/auth/v1/token":
                    let status = refreshes.value.isEmpty ? 500 : refreshes.value.removeFirst()
                    guard status == 200 else { return server.reply(status, ["error": "unavailable"]) }
                    issued.value += 1
                    return refreshed(user, token: "token-\(issued.value)")
                case VoteWire.rpcPath:
                    bearers.value.append(request.value(forHTTPHeaderField: "Authorization") ?? "")
                    return votes.value.isEmpty ? nil : server.reply(votes.value.removeFirst(), ["message": "JWT expired"])
                default:
                    return nil
                }
            }
            @MainActor func sent() -> [String] { server.log.map { "\($0.method) \($0.path)" } }

            votes.value = [401]
            refreshes.value = [500]
            server.clearLog()
            device.votes.setVote(true, itemID: plan, listID: stop)
            await device.votes.settle()
            #expect(sent() == ["POST \(VoteWire.rpcPath)", "POST /auth/v1/token"])
            #expect((server.log.last?.body as? NSDictionary) == ["refresh_token": "refresh"])
            #expect(device.votes.outbox.count == 1 && device.clock.delays == [1])

            votes.value = [401, 401]
            refreshes.value = [200]
            server.clearLog()
            bearers.value = []
            await device.votes.flush()
            await device.votes.settle()
            #expect(sent() == ["POST \(VoteWire.rpcPath)", "POST /auth/v1/token", "POST \(VoteWire.rpcPath)"])
            #expect(bearers.value == ["Bearer token", "Bearer token-1"] && device.votes.outbox.count == 1 && device.clock.delays == [1, 2])

            votes.value = [401]
            refreshes.value = [200]
            server.clearLog()
            bearers.value = []
            await device.votes.flush()
            await device.votes.settle()
            #expect(sent() == ["POST \(VoteWire.rpcPath)", "POST /auth/v1/token", "POST \(VoteWire.rpcPath)"])
            #expect(bearers.value == ["Bearer token-1", "Bearer token-2"])
            let body: NSDictionary = ["p_list": lower(stop), "p_item": lower(plan), "p_voted": true]
            #expect(server.votes.compactMap { $0.body as? NSDictionary } == [body, body])
            #expect(device.votes.outbox.isEmpty && device.clock.delays == [1, 2])
            #expect(server.row(item: plan, user: device.me)?["voted"] as? Bool == true)
        }
    }

    // MARK: suspend and settle

    /// A send under way when the store is suspended: the run's task is cancelled, so the reply is dropped (the op
    /// stays, to be sent again) and nothing after it is sent; the cancelled reply reads as network trouble.
    @Test func suspendStopsABillRunAndDropsTheReplyUnderWay() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let server = device.server
        server.offline = true
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        try device.bills.setClaim(parts: unit, line: bill.lines[1].id, participant: me, bill: bill.id)
        await device.bills.settle()
        let queued = device.bills.outbox.map(\.rowID)
        #expect(queued.count == 2)
        let gate = RequestGate()
        server.intercept = { request in
            guard request.url?.path == "/rest/v1/bill_claims" else { return nil }
            await gate.hold()
            return server.respond(request)   // it lands
        }
        server.offline = false
        server.clearLog()
        device.clock.delays = []
        let run = Task { await device.bills.flush() }
        await gate.untilHolding()
        device.bills.suspend()
        gate.release()
        await run.value
        await device.bills.settle()
        #expect(summary(server.writes) == ["POST bill_claims"], "Nothing after the one under way")
        #expect(device.bills.outbox.map(\.rowID) == queued, "Its reply was dropped")
        #expect(device.clock.delays.count == 1)
        // Resumed (a flush of its own): both go, the first again.
        server.intercept = nil
        server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        #expect(summary(server.writes) == ["POST bill_claims", "POST bill_claims"] && device.bills.outbox.isEmpty)
    }

    @Test func suspendStopsAVoteRunAndDropsTheReplyUnderWay() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), first = UUID(), second = UUID()
        let server = device.server
        server.offline = true
        device.votes.setVote(true, itemID: first, listID: stop)
        device.votes.setVote(true, itemID: second, listID: stop)
        await device.votes.settle()
        #expect(device.votes.outbox.map(\.itemID) == [first, second])
        let gate = RequestGate()
        server.intercept = { request in
            guard request.url?.path == VoteWire.rpcPath else { return nil }
            await gate.hold()
            return server.respond(request)
        }
        server.offline = false
        server.clearLog()
        device.clock.delays = []
        let run = Task { await device.votes.flush() }
        await gate.untilHolding()
        device.votes.suspend()
        gate.release()
        await run.value
        await device.votes.settle()
        #expect(server.votes.count == 1 && device.votes.outbox.map(\.itemID) == [first, second], "The reply was dropped; nothing after it")
        #expect(device.clock.delays.count == 1)
        server.intercept = nil
        server.clearLog()
        await device.votes.flush()
        await device.votes.settle()
        #expect(server.votes.count == 2 && device.votes.outbox.isEmpty)
    }

    /// A retry waiting out its backoff: the bills' `settle` doesn't wait for it, the votes' does; `suspend` calls it
    /// off (and the votes' `settle` stops waiting); woken, it sends.
    @Test func suspendCallsOffAWaitingRetryAndSettleWaitsOnlyForTheVotes() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let parked = ParkedSleep()
        let clock = device.clock
        let bills = SharedBills(supabase: device.manager, cacheDirectory: device.cacheDirectory, outboxURL: device.outboxURL,
                                sleep: { await parked.sleep($0) }, now: { clock.now }, calendar: BillClock.calendar)
        bills.listRole = { _ in "owner" }
        await bills.probeIfNeeded()
        await bills.settle()
        device.server.offline = true
        var draft = BillDraft(currency: "GBP", source: .manual)
        draft.lines = [BillDraft.Line(name: "Dal", quantity: 1, totalMinor: 895)]
        _ = try bills.create(draft: draft, listID: UUID(), people: [.me], payer: .me, mode: .onePaid)
        await bills.settle()
        await parked.untilParked()
        #expect(parked.waiting == 1 && parked.delays == [1], "Settled with the retry still waiting")
        let queued = bills.outbox.count
        bills.suspend()
        for _ in 0..<100 where parked.waiting > 0 { await Task.yield() }
        device.server.offline = false
        device.server.clearLog()
        for _ in 0..<100 { await Task.yield() }
        await bills.settle()
        #expect(parked.waiting == 0 && device.server.writes.isEmpty && bills.outbox.count == queued, "Called off: nothing sent")
        // Not suspended: the retry, woken, sends everything.
        device.server.offline = true
        await bills.flush()
        await parked.untilParked()
        device.server.offline = false
        device.server.clearLog()
        parked.wakeAll()
        for _ in 0..<2_000 where !bills.outbox.isEmpty {
            await Task.yield()
            await bills.settle()
        }
        #expect(bills.outbox.isEmpty && summary(device.server.writes) == ["POST bills", "POST bill_participants", "POST bill_lines", "PATCH bills"])

        let votesDevice = VoteDevice()
        defer { votesDevice.remove() }
        let votesParked = ParkedSleep()
        let votes = SharedVotes(supabase: votesDevice.manager, cacheDirectory: votesDevice.cacheDirectory, outboxURL: votesDevice.outboxURL,
                                sleep: { await votesParked.sleep($0) }, now: { clock.now })
        votes.listRole = { _ in "editor" }
        votes.isItemOnServer = { _ in true }
        await votes.probeIfNeeded()
        await votes.settle()
        votesDevice.server.offline = true
        let stop = UUID()
        votes.setVote(true, itemID: UUID(), listID: stop)
        let settled = TestBox(false)
        let settling = Task {
            await votes.settle()
            settled.value = true
        }
        await votesParked.untilParked()
        for _ in 0..<100 { await Task.yield() }
        #expect(!settled.value && votesParked.waiting == 1, "The votes' settle waits for the retry")
        votes.suspend()
        await settling.value
        #expect(settled.value && votesParked.waiting == 0 && votes.outbox.count == 1)
        votesDevice.server.clearLog()
        for _ in 0..<100 { await Task.yield() }
        #expect(votesDevice.server.votes.isEmpty, "Called off: nothing sent")
        // Not suspended: woken, it sends, and the settle that waited for it ends.
        await votes.flush()
        await votesParked.untilParked()
        votesDevice.server.offline = false
        votesDevice.server.clearLog()
        let after = Task { await votes.settle() }
        for _ in 0..<50 { await Task.yield() }
        votesParked.wakeAll()
        await after.value
        #expect(votes.outbox.isEmpty && votesDevice.server.votes.count == 1)
    }

    /// The votes' `settle` waits for a probe under way; the bills' waits only for launched work and the run.
    @Test func settleWaitsForAProbeOnlyInTheVotes() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        let gate = RequestGate()
        let held = TestBox(false)
        device.server.intercept = { request in
            guard !held.value, request.url?.query?.contains("select=id&id=eq.00000000") == true else { return nil }
            held.value = true
            await gate.hold()
            return nil
        }
        let probing = Task { await device.votes.probeIfNeeded() }
        await gate.untilHolding()
        let settled = TestBox(false)
        let settling = Task {
            await device.votes.settle()
            settled.value = true
        }
        for _ in 0..<100 { await Task.yield() }
        #expect(!settled.value)
        gate.release()
        await settling.value
        await probing.value
        #expect(settled.value && device.votes.isAvailable == true)

        let bills = BillDevice()
        defer { bills.remove() }
        let billGate = RequestGate()
        let billHeld = TestBox(false)
        bills.server.intercept = { request in
            guard !billHeld.value, request.url?.path == "/rest/v1/bills", request.url?.query?.contains("id=eq.00000000") == true else {
                return nil
            }
            billHeld.value = true
            await billGate.hold()
            return nil
        }
        let billProbe = Task { await bills.bills.probeIfNeeded() }
        await billGate.untilHolding()
        await bills.bills.settle()
        #expect(bills.bills.isAvailable == nil, "Settled with the probe still under way")
        billGate.release()
        await billProbe.value
        #expect(bills.bills.isAvailable == true)
    }

    // MARK: The runner's lines review 3 found unpinned (S1, S2, N2)

    /// Network trouble backed off to 4 s, then an account transition: the next account's first trouble waits 1 s again,
    /// in both stores, not 8 s (`OutboxRunner.reset()`'s `failures = 0`).
    @Test func anAccountTransitionStartsTheBackoffAgainAtOneSecond() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        device.server.offline = true
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        await device.bills.settle()
        await device.bills.flush()
        await device.bills.flush()
        #expect(device.clock.delays == [1, 2, 4])
        device.bills.resetForAccountTransition()
        device.server.offline = false
        await device.start()
        #expect(device.bills.isAvailable == true && device.bills.outbox.isEmpty)
        device.server.offline = true
        var draft = BillDraft(currency: "GBP", source: .manual)
        draft.lines = [BillDraft.Line(name: "Dal", quantity: 1, totalMinor: 895)]
        _ = try device.bills.create(draft: draft, listID: UUID(), people: [.me], payer: .me, mode: .onePaid)
        await device.bills.settle()
        #expect(device.clock.delays == [1, 2, 4, 1], "The next account's first trouble waits a second")

        let votes = VoteDevice()
        defer { votes.remove() }
        await votes.start()
        let stop = UUID()
        votes.server.offline = true
        votes.votes.setVote(true, itemID: UUID(), listID: stop)
        await votes.votes.settle()
        await votes.votes.flush()
        await votes.votes.flush()
        #expect(votes.clock.delays == [1, 2, 4])
        votes.votes.resetForAccountTransition()
        votes.server.offline = false
        await votes.start()
        #expect(votes.votes.isAvailable == true && votes.votes.outbox.isEmpty)
        votes.server.offline = true
        votes.votes.setVote(true, itemID: UUID(), listID: stop)
        await votes.votes.settle()
        #expect(votes.clock.delays == [1, 2, 4, 1], "The next account's first trouble waits a second")
    }

    /// The old account's send is still waiting for its reply when the transition commits: the next account's first change
    /// starts a run of its own at once, instead of joining the old account's cancelled one and sending nothing until it
    /// ends (`OutboxRunner.reset()`'s `flushTask = nil`).
    @Test func aSendHeldAcrossAnAccountTransitionDoesntHoldTheNextAccountsSends() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let server = device.server
        let gate = RequestGate()
        let held = TestBox(false)
        server.intercept = { request in
            guard !held.value, request.url?.path == "/rest/v1/bill_claims" else { return nil }
            held.value = true
            await gate.hold()
            return server.respond(request)
        }
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        await gate.untilHolding()
        device.bills.resetForAccountTransition()
        // Not `settle()`: it would wait for a run still holding the old one.
        await device.bills.probeIfNeeded()
        #expect(device.bills.isAvailable == true)
        server.clearLog()
        var draft = BillDraft(currency: "GBP", source: .manual)
        draft.lines = [BillDraft.Line(name: "Dal", quantity: 1, totalMinor: 895)]
        _ = try device.bills.create(draft: draft, listID: UUID(), people: [.me], payer: .me, mode: .onePaid)
        for _ in 0..<10_000 where !summary(server.writes).contains("POST bills") { await Task.yield() }
        #expect(gate.isHolding, "The old account's send is still waiting for its reply")
        #expect(summary(server.writes).first == "POST bills", "The next account's run started at once")
        gate.release()
        for _ in 0..<2_000 where !device.bills.outbox.isEmpty {
            await Task.yield()
            await device.bills.settle()
        }
        #expect(device.bills.outbox.isEmpty)
    }

    /// Three network errors back off to 4 s; then a refusal, an answer of the server's: the next trouble starts again at a
    /// second, not 8 s, in both stores (`runner.resetBackoff()` on `.refused`; the bills' `.answered` is in
    /// `SharedBillsBalancesTests`).
    @Test func aRefusalStartsTheBackoffAgainAtOneSecond() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let server = device.server
        server.offline = true
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        await device.bills.settle()
        await device.bills.flush()
        await device.bills.flush()
        #expect(device.clock.delays == [1, 2, 4])
        server.offline = false
        server.intercept = { request in
            request.url?.path == "/rest/v1/bill_claims"
                ? stub(403, ["code": "42501", "message": "new row violates row-level security policy for table \"bill_claims\""]) : nil
        }
        await device.bills.flush()
        await device.bills.settle()
        #expect(device.bills.outbox.isEmpty && device.bills.lastError != nil && device.clock.delays == [1, 2, 4], "Refused: dropped, explained")
        server.intercept = nil
        server.offline = true
        try device.bills.setClaim(parts: unit, line: bill.lines[1].id, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(device.clock.delays == [1, 2, 4, 1], "The next trouble waits a second")

        let votes = VoteDevice()
        defer { votes.remove() }
        await votes.start()
        let stop = UUID(), plan = UUID()
        votes.server.offline = true
        votes.votes.setVote(true, itemID: plan, listID: stop)
        await votes.votes.settle()
        await votes.votes.flush()
        await votes.votes.flush()
        #expect(votes.clock.delays == [1, 2, 4])
        votes.server.offline = false
        let voteServer = votes.server
        voteServer.intercept = { request in
            request.url?.path == VoteWire.rpcPath ? voteServer.reply(403, ["code": "42501", "message": "Only members can vote"]) : nil
        }
        await votes.votes.flush()
        await votes.votes.settle()
        #expect(votes.votes.outbox.isEmpty && votes.clock.delays == [1, 2, 4], "Refused: dropped")
        voteServer.intercept = nil
        voteServer.offline = true
        votes.votes.setVote(true, itemID: plan, listID: stop)
        await votes.votes.settle()
        #expect(votes.clock.delays == [1, 2, 4, 1], "The next trouble waits a second")
    }

    /// A pull launched for a screen (`open`) is reading when the store is suspended: it's called off, so the rows it was
    /// reading aren't shown; opened again, they are (`OutboxRunner.suspend()` cancels the launched work).
    @Test func suspendCallsOffAPullUnderWay() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID(), bill = UUID()
        device.server.put("bills", ["id": lower(bill), "list_id": lower(list), "merchant": "Dishoom", "currency": "GBP", "status": "open",
                                    "mode": "one_paid", "source": "manual", "created_by": samUser])
        let gate = RequestGate()
        let held = TestBox(false)
        device.server.intercept = { request in
            guard !held.value, request.url?.path == "/rest/v1/bills", request.url?.query?.contains("list_id=eq.\(lower(list))") == true else {
                return nil
            }
            held.value = true
            await gate.hold()
            return nil   // then the server answers
        }
        device.bills.open(listID: list)
        await gate.untilHolding()
        device.bills.suspend()
        gate.release()
        for _ in 0..<1_000 { await Task.yield() }
        try await Task.sleep(for: .milliseconds(50))
        for _ in 0..<1_000 { await Task.yield() }
        await device.bills.settle()
        #expect(device.bills.bill(id: bill) == nil && !device.bills.hasPulled(listID: list), "Called off: what it read isn't shown")
        device.bills.open(listID: list)
        await device.bills.settle()
        #expect(device.bills.bill(id: bill)?.merchant == "Dishoom" && device.bills.hasPulled(listID: list), "Opened again, it's pulled")
    }

    /// A retry wakes while a run launched separately is waiting for its reply: it waits for that run, then runs once more
    /// of its own (`flushAfterCurrent`), which sends what the run left after network trouble. (Joining the run, as
    /// `flush()` does, would leave the outbox to the next retry.)
    @Test func aRetryWaitsForTheRunUnderWayThenRunsAgain() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let parked = ParkedSleep()
        let clock = device.clock
        let bills = SharedBills(supabase: device.manager, cacheDirectory: device.cacheDirectory, outboxURL: device.outboxURL,
                                sleep: { await parked.sleep($0) }, now: { clock.now }, calendar: BillClock.calendar)
        bills.listRole = { _ in "owner" }
        await bills.probeIfNeeded()
        await bills.settle()
        let server = device.server
        server.offline = true
        var draft = BillDraft(currency: "GBP", source: .manual)
        draft.lines = [BillDraft.Line(name: "Dal", quantity: 1, totalMinor: 895)]
        _ = try bills.create(draft: draft, listID: UUID(), people: [.me], payer: .me, mode: .onePaid)
        await bills.settle()
        await parked.untilParked()
        #expect(parked.delays == [1] && parked.waiting == 1, "A retry waits out its second")
        // A run of its own (a reconnect's) reaches the server, which answers 503 once it lets the reply go.
        server.offline = false
        server.clearLog()
        let gate = RequestGate()
        let held = TestBox(false)
        server.intercept = { request in
            guard !held.value, request.url?.path == "/rest/v1/bills" else { return nil }
            held.value = true
            await gate.hold()
            return stub(503, ["message": "unavailable"])
        }
        let run = Task { await bills.flush() }
        await gate.untilHolding()
        parked.wakeAll()
        for _ in 0..<200 { await Task.yield() }
        #expect(summary(server.writes) == ["POST bills"], "The woken retry waits for the run under way")
        gate.release()
        await run.value
        for _ in 0..<2_000 where !bills.outbox.isEmpty {
            await Task.yield()
            await bills.settle()
        }
        #expect(bills.outbox.isEmpty, "The retry's own run sent what the 503 left")
        #expect(summary(server.writes) == ["POST bills", "POST bills", "POST bill_participants", "POST bill_lines", "PATCH bills"])
        #expect(parked.delays == [1, 2], "The 503 backed off once more, as before")
        bills.suspend()
        for _ in 0..<100 where parked.waiting > 0 { await Task.yield() }
    }

    /// Every file the two stores write (both outboxes and caches, the dismissed payments) is written atomically and kept
    /// readable once the device has been unlocked after a restart: one option for all five, which the simulator can't
    /// report, so its value is pinned here.
    @Test func theStoresFilesAreWrittenAtomicallyAndProtectedUntilFirstUnlock() {
        #expect(ScopedJSONFile.writeOptions == [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        for other: Data.WritingOptions in [.noFileProtection, .completeFileProtection, .completeFileProtectionUnlessOpen] {
            #expect(ScopedJSONFile.writeOptions != [.atomic, other], "Not another protection class")
        }
    }
}
