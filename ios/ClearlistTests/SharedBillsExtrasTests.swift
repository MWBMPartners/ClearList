//
//  SharedBillsExtrasTests.swift
//  ClearlistTests
//
//  M9d's shared-store tests (docs/plans/designs/M9d-grocery-splits-optout-price.md §1.5–§1.6, §2.4, §5.2):
//  `SharedBills` over `BillServer` answering as a server with `20261107200000_bill_extras.sql` (`hasExtras`: the
//  probe, `bills.receipt_id` with its one-live-split index and pin, `bill_claims.had_none` with its trigger).
//  Grocery splits' inserts and pre-filled claims, the "already split" refusal, the mark op, the unfiltered pull,
//  snapshots and the optimistic state of marks, who may mark, the extras probe, and `itemAdders`. Android ports
//  these under the same names (`core/data` `SharedBillsTest`, `core/network` `SupabaseRestTest`).
//

import Foundation
import Testing
@testable import Clearlist

private func lowered(_ id: UUID) -> String { id.uuidString.lowercased() }
private let unit = BillMath.partsPerUnit
/// Sam, another member of the list.
private let sam = "00000000-0000-4000-8000-00000000005a"

private func payload(_ request: BillServer.Request) -> [String: Any] { request.body as? [String: Any] ?? [:] }
private func payloads(_ request: BillServer.Request) -> [[String: Any]] {
    request.body as? [[String: Any]] ?? [request.body as? [String: Any] ?? [:]]
}
private func names(_ requests: [BillServer.Request]) -> [String] {
    requests.map { "\($0.method) \($0.path.replacingOccurrences(of: "/rest/v1/", with: ""))" }
}
private func number(_ value: Any?) -> Int64? { (value as? NSNumber)?.int64Value }
private func stub(_ status: Int, _ json: Any) -> (Data, URLResponse) {
    ((try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8),
     HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

/// A signed-in device over a server with the bill extras, its probes answered.
@MainActor private func extrasDevice(role: String = "owner") async -> BillDevice {
    let device = BillDevice()
    device.server.hasExtras = true
    device.role = role
    await device.start()
    return device
}

/// A grocery split of `receipt` (M9d §1.3–1.5) as the editor hands it over: Milk q2 £2.50 for Sam, Bread £1.45 for
/// me, Eggs £3.00 for Sam and Jo (a guest), Bananas £0.82 for nobody, Cheese £4.00 for Tom (not on the bill), Tea
/// £1.00 for me named three ways; a 50p saving. You, Sam and Jo; You paid.
private func groceryDraft(receipt: UUID, me: String) -> (draft: BillDraft, people: [BillPerson]) {
    var draft = BillDraft(currency: "GBP", source: .scan)
    draft.receiptID = receipt
    draft.merchant = "Tesco"
    draft.billDate = "2026-11-12"
    draft.discount = BillMath.Extra(amountMinor: 50, split: .proRata)
    draft.lines = [BillDraft.Line(name: "Milk", quantity: 2, totalMinor: 250, claimants: [.member(userID: sam)]),
                   BillDraft.Line(name: "Bread", totalMinor: 145, claimants: [.me]),
                   BillDraft.Line(name: "Eggs", totalMinor: 300, claimants: [.member(userID: sam), .guest(name: "Jo")]),
                   BillDraft.Line(name: "Bananas", totalMinor: 82),
                   BillDraft.Line(name: "Cheese", totalMinor: 400, claimants: [.guest(name: "Tom")]),
                   BillDraft.Line(name: "Tea", totalMinor: 100, claimants: [.me, .member(userID: me.uppercased()), .me])]
    return (draft, [.me, .member(userID: sam), .guest(name: "Jo")])
}

extension SharedBillsTests {
    // MARK: Grocery splits (M9.9)

    @Test func prefilledClaimsGoAfterTheLinesAndBeforeTheAlert() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        let list = UUID(), receipt = UUID()
        let (draft, people) = groceryDraft(receipt: receipt, me: device.me)
        let bill = try device.bills.create(draft: draft, listID: list, people: people, payer: .me, mode: .onePaid)
        // Shown at once, before the upload: each line's people share it evenly; Tom isn't on the bill.
        let mine = try #require(device.bills.myParticipantID(in: bill))
        let samsPlace = try #require(bill.participants.first { $0.userID == sam }).id
        let jo = try #require(bill.participants.first { $0.isGuest }).id
        let line = { (name: String) in bill.lines.first { $0.name == name }!.id }
        #expect(bill.parts(of: samsPlace, line: line("Milk")) == 2 * unit && bill.parts(of: mine, line: line("Bread")) == unit)
        #expect(bill.parts(of: samsPlace, line: line("Eggs")) == unit / 2 && bill.parts(of: jo, line: line("Eggs")) == unit / 2)
        #expect(bill.parts(of: mine, line: line("Tea")) == unit, "Me named three ways is one place, with all of it")
        #expect(!bill.claims.contains { $0.lineID == line("Bananas") || $0.lineID == line("Cheese") }, "Nobody, or nobody on the bill")
        await device.bills.settle()

        let writes = device.server.writes
        #expect(names(writes) == ["POST bills", "POST bill_participants", "POST bill_participants", "POST bill_lines", "PATCH bills",
                                  "POST bill_claims", "POST bill_claims", "POST bill_claims", "POST bill_claims", "POST bill_claims",
                                  "POST /functions/v1/list-notify"],
                "The claims after the lines and the payer, the announcement last")
        let sent = writes.filter { $0.path == "/rest/v1/bill_claims" }
        #expect(sent.allSatisfy { Set(payload($0).keys) == ["line_id", "participant_id", "parts"] }, "Plain claims: never had_none")
        #expect(sent.allSatisfy { $0.prefer == "resolution=merge-duplicates,return=representation" && $0.query == "on_conflict=line_id,participant_id" })
        let order = sent.map { "\(payload($0)["line_id"] as? String ?? ""):\(payload($0)["participant_id"] as? String ?? "")" }
        // Lines in step order, people in rank order (BillMath.prefilledClaims), one op per claim.
        let groups = [line("Milk"): [samsPlace], line("Bread"): [mine], line("Eggs"): [samsPlace, jo], line("Tea"): [mine]]
        var stored = bill
        stored.claims = []
        let expected = BillMath.prefilledClaims(groups, in: stored.input)
        #expect(order == expected.map { "\(lowered($0.lineID)):\(lowered($0.participantID))" })
        let eggs = BillMath.rankOrder([samsPlace, jo], billID: bill.id).map { "\(lowered(line("Eggs"))):\(lowered($0))" }
        #expect(order == ["\(lowered(line("Milk"))):\(lowered(samsPlace))", "\(lowered(line("Bread"))):\(lowered(mine))"] + eggs
                + ["\(lowered(line("Tea"))):\(lowered(mine))"])
        #expect(sent.map { number(payload($0)["parts"]) } == expected.map(\.parts))
        // The server holds them, and the device shows the server's rows.
        #expect(device.server.rows("bill_claims").count == 5 && device.bills.outbox.isEmpty)
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(Set(shown.claims) == Set(bill.claims) && shown.receiptID == receipt)
        let result = try #require(shown.result)
        #expect(result.unclaimed.total > 0, "Bananas and Cheese wait for someone to pick them")

        // Rank order comes from the bill's and the places' ids, so ten more splits (queued offline) pin it: a line
        // for all three named in another order, then one for two.
        device.server.offline = true
        for _ in 0..<10 {
            var more = BillDraft(currency: "GBP", source: .scan)
            more.receiptID = UUID()
            more.lines = [BillDraft.Line(name: "Wine", totalMinor: 900, claimants: [.guest(name: "Jo"), .me, .member(userID: sam)]),
                          BillDraft.Line(name: "Pasta", totalMinor: 600, claimants: [.member(userID: sam), .guest(name: "Jo")])]
            let made = try device.bills.create(draft: more, listID: list, people: people, payer: .me, mode: .onePaid)
            let ops = device.bills.outbox.filter { $0.billID == made.id }
            #expect(ops.map { "\($0.kind.rawValue) \($0.table)" } == ["insert bills", "insertMany bill_participants", "insertMany bill_lines",
                                                                      "patch bills"] + Array(repeating: "claim bill_claims", count: 5)
                                                                      + ["notify bills"])
            let wine = made.lines[0].id, pasta = made.lines[1].id
            let two = made.participants.filter { $0.userID == sam || $0.isGuest }.map(\.id)
            let expected = BillMath.rankOrder(made.participants.map(\.id), billID: made.id).map { "\(lowered(wine)):\(lowered($0))" }
                + BillMath.rankOrder(two, billID: made.id).map { "\(lowered(pasta)):\(lowered($0))" }
            #expect(ops.filter { $0.kind == .claim }.map(\.rowID) == expected)
        }
    }

    @Test func receiptIDGoesOutOnlyWhenSet() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        let list = UUID(), receipt = UUID()
        let (draft, people) = groceryDraft(receipt: receipt, me: device.me)
        let split = try device.bills.create(draft: draft, listID: list, people: people, payer: .me, mode: .onePaid)
        await device.bills.settle()
        let insert = payload(try #require(device.server.writes.first { $0.method == "POST" && $0.path == "/rest/v1/bills" }))
        #expect(insert["receipt_id"] as? String == lowered(receipt), "A grocery split's insert carries its receipt, lowercase")
        #expect(device.server.row("bills", lowered(split.id))?["receipt_id"] as? String == lowered(receipt))
        #expect(device.bills.bill(id: split.id)?.receiptID == receipt, "Read back from the stored row")

        // Any other bill's insert never names it.
        device.server.clearLog()
        let plain = try await device.createBill(on: list)
        let plainInsert = payload(try #require(device.server.writes.first { $0.method == "POST" && $0.path == "/rest/v1/bills" }))
        #expect(plainInsert["receipt_id"] == nil)
        #expect(device.bills.bill(id: plain.id)?.receiptID == nil)

        // Edits, closing and reopening never carry it (it's fixed after the insert), offline or not.
        device.server.clearLog()
        var edited = try #require(device.bills.bill(id: split.id))
        edited.merchant = "Tesco Express"
        edited.receiptID = UUID()
        try device.bills.update(bill: edited)
        try device.bills.close(bill: split.id)
        try device.bills.reopen(bill: split.id)
        await device.bills.settle()
        #expect(names(device.server.writes) == ["PATCH bills", "PATCH bills", "PATCH bills"])
        #expect(device.server.writes.allSatisfy { payload($0)["receipt_id"] == nil })
        #expect(device.bills.bill(id: split.id)?.receiptID == receipt)
        // A split edited before it's sent: only its insert carries the receipt.
        device.server.offline = true
        let other = UUID()
        let queued = try device.bills.create(draft: groceryDraft(receipt: other, me: device.me).draft, listID: list, people: people,
                                             payer: .me, mode: .onePaid)
        var renamed = try #require(device.bills.bill(id: queued.id))
        renamed.merchant = "Sainsbury's"
        try device.bills.update(bill: renamed)
        await device.bills.settle()
        let ops = device.bills.outbox.filter { $0.billID == queued.id && $0.table == "bills" }
        #expect((ops.first?.body as? [String: Any])?["receipt_id"] as? String == lowered(other))
        #expect(ops.dropFirst().allSatisfy { ($0.body as? [String: Any])?["receipt_id"] == nil })
        #expect(device.bills.bill(id: queued.id)?.receiptID == other, "Shown from the unsent insert")
    }

    @Test func aSecondSplitIsRefusedAsAlreadySplitAndDropsItsOps() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        let list = UUID(), receipt = UUID()
        let (draft, people) = groceryDraft(receipt: receipt, me: device.me)
        let first = try device.bills.create(draft: draft, listID: list, people: people, payer: .me, mode: .onePaid)
        await device.bills.settle()
        // On this device: the list already has a live split of this receipt.
        device.server.clearLog()
        #expect(throws: BillStoreError.alreadySplit) {
            try device.bills.create(draft: draft, listID: list, people: people, payer: .me, mode: .onePaid)
        }
        #expect(device.bills.outbox.isEmpty && device.server.writes.isEmpty, "Nothing queued")
        #expect(BillStoreError.alreadySplit.errorDescription == "This receipt is already split.")
        #expect(device.bills.split(receiptID: receipt, listID: list)?.id == first.id)

        // Sam split another receipt on this list from his phone; this one hasn't heard and splits it too.
        let theirs = UUID(), samsBill = UUID()
        device.server.put("bills", ["id": lowered(samsBill), "list_id": lowered(list), "created_by": sam, "status": "open", "currency": "GBP",
                                    "source": "scan", "mode": "one_paid", "receipt_id": lowered(theirs)])
        device.server.clearLog()
        let second = try device.bills.create(draft: groceryDraft(receipt: theirs, me: device.me).draft, listID: list, people: people,
                                             payer: .me, mode: .onePaid)
        await device.bills.settle()
        #expect(names(device.server.writes) == ["POST bills"], "Refused 409 23505: the bill's other ops went with it")
        #expect(device.bills.outbox.isEmpty)
        #expect(device.bills.lastError?.message == "This receipt is already split.")
        #expect(device.bills.bill(id: second.id) == nil)
        #expect(device.bills.split(receiptID: theirs, listID: list)?.id == samsBill, "Pulled: the existing split shows")
        #expect(device.server.rows("bill_claims").allSatisfy { $0["bill_id"] as? String != lowered(second.id) })

        // A 23505 to a bill insert without a receipt keeps its old meaning.
        device.server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bills" else { return nil }
            return stub(409, ["code": "23505", "message": "duplicate key value violates unique constraint \"bills_pkey\""])
        }
        try await device.createBill(on: list)
        device.server.intercept = nil
        #expect(device.bills.lastError?.message == "You can't change this bill.")

        // The same id again (its reply was lost) is ignored as a duplicate, not refused.
        let lost = UUID()
        let server = device.server
        let landed = TestBox(false)
        server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bills", !landed.value else { return nil }
            landed.value = true
            _ = server.respond(request)
            throw URLError(.networkConnectionLost)
        }
        if let error = device.bills.lastError { device.bills.clearError(error) }
        let retried = try device.bills.create(draft: groceryDraft(receipt: lost, me: device.me).draft, listID: list, people: people,
                                              payer: .me, mode: .onePaid)
        await device.bills.settle()
        server.intercept = nil
        await device.bills.flush()
        await device.bills.settle()
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)
        #expect(device.bills.bill(id: retried.id)?.claims.isEmpty == false, "Its people, lines and claims went after it")

        // A deleted split frees its receipt; another list may split it too.
        try device.bills.delete(bill: first.id)
        await device.bills.settle()
        #expect(device.bills.split(receiptID: receipt, listID: list) == nil)
        // (Each split's lines are new rows, as GrocerySplit.draft makes them.)
        let again = try device.bills.create(draft: groceryDraft(receipt: receipt, me: device.me).draft, listID: list, people: people,
                                            payer: .me, mode: .onePaid)
        let elsewhere = try device.bills.create(draft: groceryDraft(receipt: receipt, me: device.me).draft, listID: UUID(), people: people,
                                                payer: .me, mode: .onePaid)
        await device.bills.settle()
        #expect(device.bills.lastError == nil && device.bills.outbox.isEmpty)
        #expect(device.server.row("bills", lowered(again.id)) != nil && device.server.row("bills", lowered(elsewhere.id)) != nil)
    }

    // MARK: "I didn't have any" (M9.10)

    @Test func hadNoneGoesOutAsAClaimWithTheMark() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        let bill = try await device.createBill(on: UUID())
        let mine = try #require(device.bills.myParticipantID(in: bill))
        let jo = try #require(bill.participants.first { $0.isGuest }).id
        let peroni = bill.lines[0].id, dal = bill.lines[1].id
        let pair = BillMath.LinePerson(lineID: peroni, participantID: mine)
        try device.bills.setClaim(parts: unit, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        device.server.clearLog()

        // One write: the pair's claim upsert with no parts and the mark.
        try device.bills.setHadNone(true, line: peroni, participant: mine, bill: bill.id)
        var shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.hadNone == [pair] && shown.parts(of: mine, line: peroni) == 0, "Shown at once")
        #expect(device.bills.outbox.map(\.kind) == [.claim] && device.bills.outbox.first?.rowID == "\(lowered(peroni)):\(lowered(mine))")
        await device.bills.settle()
        let mark = try #require(device.server.writes.first)
        #expect(device.server.writes.count == 1)
        #expect(mark.method == "POST" && mark.path == "/rest/v1/bill_claims" && mark.query == "on_conflict=line_id,participant_id")
        #expect(mark.prefer == "resolution=merge-duplicates,return=representation")
        #expect(payload(mark) as NSDictionary == ["line_id": lowered(peroni), "participant_id": lowered(mine), "parts": 0, "had_none": true])
        #expect(payload(mark)["had_none"] as? Bool == true)
        let row = try #require(device.server.row("bill_claims", "\(lowered(peroni)):\(lowered(mine))"))
        #expect(number(row["parts"]) == 0 && row["had_none"] as? Bool == true)
        shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.hadNone == [pair] && shown.claims.isEmpty, "The stored row is a mark")

        // Saying it again sends nothing; undoing it sends the mark cleared, parts still 0.
        device.server.clearLog()
        try device.bills.setHadNone(true, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        #expect(device.server.writes.isEmpty)
        try device.bills.setHadNone(false, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        let undo = try #require(device.server.writes.first)
        #expect(payload(undo) as NSDictionary == ["line_id": lowered(peroni), "participant_id": lowered(mine), "parts": 0, "had_none": false])
        #expect(payload(undo)["had_none"] as? Bool == false)
        #expect(device.bills.bill(id: bill.id)?.hadNone.isEmpty == true)
        #expect(device.server.row("bill_claims", "\(lowered(peroni)):\(lowered(mine))")?["had_none"] as? Bool == false)
        device.server.clearLog()
        try device.bills.setHadNone(false, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        #expect(device.server.writes.isEmpty, "Nothing to clear")

        // A manager marks a guest's place.
        try device.bills.setHadNone(true, line: dal, participant: jo, bill: bill.id)
        await device.bills.settle()
        #expect(payload(try #require(device.server.writes.last))["had_none"] as? Bool == true)
        #expect(device.bills.bill(id: bill.id)?.hadNone == [BillMath.LinePerson(lineID: dal, participantID: jo)])

        // Offline taps on one pair coalesce like claims: the last body, in the first one's place.
        device.server.offline = true
        try device.bills.setHadNone(true, line: peroni, participant: mine, bill: bill.id)
        try device.bills.setClaim(parts: unit, line: peroni, participant: mine, bill: bill.id)
        try device.bills.setHadNone(true, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.outbox.count == 1)
        #expect((device.bills.outbox.first?.body as? [String: Any])?["had_none"] as? Bool == true)
        #expect(device.bills.bill(id: bill.id)?.hadNone.contains(pair) == true)
        device.server.offline = false
        await device.bills.flush()
        await device.bills.settle()
        // A line or place that isn't on the bill; then a closed bill, which takes no marks.
        #expect(throws: BillStoreError.notFound) { try device.bills.setHadNone(true, line: UUID(), participant: mine, bill: bill.id) }
        #expect(throws: BillStoreError.notFound) { try device.bills.setHadNone(true, line: peroni, participant: UUID(), bill: bill.id) }
        try device.bills.close(bill: bill.id)
        #expect(throws: BillStoreError.closed) { try device.bills.setHadNone(false, line: peroni, participant: mine, bill: bill.id) }
        #expect(!device.bills.canMarkHadNone(for: mine, in: try #require(device.bills.bill(id: bill.id))))
        await device.bills.settle()
    }

    @Test func aPlainUnclaimStillSendsOnlyParts() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        let bill = try await device.createBill(on: UUID())
        let mine = try #require(device.bills.myParticipantID(in: bill))
        let dal = bill.lines[1].id, peroni = bill.lines[0].id
        let pair = BillMath.LinePerson(lineID: dal, participantID: mine)
        try device.bills.setHadNone(true, line: dal, participant: mine, bill: bill.id)
        await device.bills.settle()

        // An unclaim of the marked pair (Share Among's 0, say) offline: the mark stays shown, as the server keeps it.
        device.server.offline = true
        try device.bills.setClaims([BillMath.Claim(lineID: dal, participantID: mine, parts: 0),
                                    BillMath.Claim(lineID: peroni, participantID: mine, parts: unit)], bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.bill(id: bill.id)?.hadNone == [pair], "An unclaim never clears a mark")
        #expect(device.bills.outbox.allSatisfy { Set(($0.body as? [String: Any] ?? [:]).keys) == ["line_id", "participant_id", "parts"] })
        device.server.offline = false
        device.server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        let sent = device.server.writes.filter { $0.path == "/rest/v1/bill_claims" }
        #expect(sent.count == 2 && sent.allSatisfy { Set(payload($0).keys) == ["line_id", "participant_id", "parts"] })
        #expect(device.server.row("bill_claims", "\(lowered(dal)):\(lowered(mine))")?["had_none"] as? Bool == true, "Kept on the server")
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.hadNone == [pair] && shown.parts(of: mine, line: peroni) == unit)
    }

    @Test func pullsKeepMarksAndSnapshotsReadThem() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        let list = UUID()
        let bill = try await device.createBill(on: list)
        let mine = try #require(device.bills.myParticipantID(in: bill))
        let samsPlace = try #require(bill.participants.first { $0.userID == sam }).id
        let jo = try #require(bill.participants.first { $0.isGuest }).id
        let peroni = bill.lines[0].id, dal = bill.lines[1].id
        let b = lowered(bill.id)
        func claim(_ line: UUID, _ person: UUID, _ parts: Int64, _ hadNone: Bool?) -> [String: Any] {
            var row: [String: Any] = ["line_id": lowered(line), "participant_id": lowered(person), "bill_id": b, "parts": parts]
            if let hadNone { row["had_none"] = hadNone }
            return row
        }
        // Rows of every kind on the server: a mark, an unclaim, a claim, an older server's unclaim without the
        // column, a row with parts and the flag (it's a claim), and a mark on a line that was removed.
        device.server.put("bill_claims", claim(peroni, samsPlace, 0, true))
        device.server.put("bill_claims", claim(peroni, jo, 0, false))
        device.server.put("bill_claims", claim(dal, samsPlace, unit, false))
        device.server.put("bill_claims", claim(dal, jo, 0, nil))
        device.server.put("bill_claims", claim(peroni, mine, unit, true))
        let naan = UUID()
        device.server.put("bill_lines", ["id": lowered(naan), "bill_id": b, "name": "Naan", "quantity": 1, "total_minor": 300, "position": 2,
                                         "deleted_at": "2026-11-12T10:00:00Z"])
        device.server.put("bill_claims", claim(naan, jo, 0, true))
        device.server.clearLog()
        await device.bills.refresh(listIDs: [list])

        let get = try #require(device.server.log.first { $0.method == "GET" && $0.path == "/rest/v1/bill_claims" })
        #expect(get.query.hasPrefix("list_id=eq.\(lowered(list))&select=*&order=line_id.asc,participant_id.asc"))
        #expect(!get.query.contains("parts"), "No parts filter: a pull replaces the rows, marks included")
        var shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.hadNone == [BillMath.LinePerson(lineID: peroni, participantID: samsPlace)])
        #expect(Set(shown.claims) == [BillMath.Claim(lineID: dal, participantID: samsPlace, parts: unit),
                                      BillMath.Claim(lineID: peroni, participantID: mine, parts: unit)])
        #expect(BillMath.countedHadNone(shown.input) == [peroni: [samsPlace]])

        // Realtime rows are whole rows: Jo says so on the channel, then takes it back.
        func change(_ row: [String: Any]) {
            var row = row
            row["list_id"] = lowered(list)
            row["updated_at"] = device.server.stamp()
            device.bills.apply(RealtimePostgresChange(kind: .update, table: "bill_claims", record: row, oldRecord: [:]))
        }
        change(claim(dal, jo, 0, true))
        #expect(device.bills.bill(id: bill.id)?.hadNone.contains(BillMath.LinePerson(lineID: dal, participantID: jo)) == true)
        change(claim(dal, jo, 0, false))
        #expect(device.bills.bill(id: bill.id)?.hadNone.contains(BillMath.LinePerson(lineID: dal, participantID: jo)) == false)

        // The cache keeps them: launched again offline, the marks show.
        device.server.offline = true
        device.restart()
        device.bills.open(listID: list)
        await device.bills.settle()
        shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.hadNone == [BillMath.LinePerson(lineID: peroni, participantID: samsPlace)])

        // An older server (no column): its rows read as no marks, and the same pull works.
        let old = BillDevice()
        defer { old.remove() }
        await old.start()
        #expect(old.bills.extrasAvailable == false)
        let oldBill = try await old.createBill(on: list)
        let oldMine = try #require(old.bills.myParticipantID(in: oldBill))
        try old.bills.setClaim(parts: unit, line: oldBill.lines[0].id, participant: oldMine, bill: oldBill.id)
        try old.bills.setClaim(parts: 0, line: oldBill.lines[0].id, participant: oldMine, bill: oldBill.id)
        await old.bills.settle()
        await old.bills.refresh(listIDs: [list])
        #expect(old.server.rows("bill_claims").count == 1 && old.bills.bill(id: oldBill.id)?.hadNone.isEmpty == true)
        #expect(old.bills.bill(id: oldBill.id)?.claims.isEmpty == true && old.bills.lastError == nil)
    }

    @Test func aClaimOverAMarkShowsTheClaim() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        let bill = try await device.createBill(on: UUID())
        let mine = try #require(device.bills.myParticipantID(in: bill))
        let peroni = bill.lines[0].id
        try device.bills.setHadNone(true, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.bill(id: bill.id)?.hadNone.isEmpty == false)

        // Tapping the line claims one (offline: shown at once), and the claim wins over the mark.
        device.server.offline = true
        try device.bills.setClaim(parts: unit, line: peroni, participant: mine, bill: bill.id)
        var shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.parts(of: mine, line: peroni) == unit && shown.hadNone.isEmpty, "A claim wins, before the upload")
        #expect(BillMath.countedHadNone(shown.input).isEmpty)
        device.server.offline = false
        device.server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        let sent = try #require(device.server.writes.first)
        #expect(Set(payload(sent).keys) == ["line_id", "participant_id", "parts"], "The server clears the mark itself")
        let row = try #require(device.server.row("bill_claims", "\(lowered(peroni)):\(lowered(mine))"))
        #expect(number(row["parts"]) == unit && row["had_none"] as? Bool == false)
        shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.parts(of: mine, line: peroni) == unit && shown.hadNone.isEmpty)

        // An older app's claim on a marked place arrives as a whole row with parts: it's a claim.
        try device.bills.setHadNone(true, line: bill.lines[1].id, participant: mine, bill: bill.id)
        await device.bills.settle()
        device.bills.apply(RealtimePostgresChange(kind: .update, table: "bill_claims", record: [
            "line_id": lowered(bill.lines[1].id), "participant_id": lowered(mine), "bill_id": lowered(bill.id), "list_id": lowered(bill.listID!),
            "parts": unit, "had_none": false, "last_modified_by": sam, "updated_at": device.server.stamp()], oldRecord: [:]))
        shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.parts(of: mine, line: bill.lines[1].id) == unit && shown.hadNone.isEmpty)
    }

    @Test func managersCantMarkMembers() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        let list = UUID()
        let bill = try await device.createBill(on: list)
        let mine = try #require(device.bills.myParticipantID(in: bill))
        let samsPlace = try #require(bill.participants.first { $0.userID == sam }).id
        let jo = try #require(bill.participants.first { $0.isGuest }).id
        let former = UUID()
        device.server.put("bill_participants", ["id": lowered(former), "bill_id": lowered(bill.id), "kind": "former", "position": 9])
        await device.bills.refresh(listIDs: [list])
        let managed = try #require(device.bills.bill(id: bill.id))
        #expect(device.bills.canManage(managed))
        let dal = bill.lines[1].id
        // The rule (both stores): my own place; as a manager, guests' and former members' places; never another member's.
        #expect(BillRules.canMarkHadNone(mine, in: managed, mine: mine, manages: false))
        #expect(!BillRules.canMarkHadNone(jo, in: managed, mine: mine, manages: false))
        #expect(BillRules.canMarkHadNone(jo, in: managed, mine: mine, manages: true))
        #expect(BillRules.canMarkHadNone(former, in: managed, mine: mine, manages: true))
        #expect(!BillRules.canMarkHadNone(samsPlace, in: managed, mine: mine, manages: true))
        #expect(!BillRules.canMarkHadNone(UUID(), in: managed, mine: mine, manages: true))
        #expect(device.bills.canMarkHadNone(for: mine, in: managed) && device.bills.canMarkHadNone(for: jo, in: managed))
        #expect(device.bills.canMarkHadNone(for: former, in: managed))
        #expect(!device.bills.canMarkHadNone(for: samsPlace, in: managed), "Not even the owner")
        device.server.clearLog()
        #expect(throws: BillStoreError.forbidden) { try device.bills.setHadNone(true, line: dal, participant: samsPlace, bill: bill.id) }
        #expect(device.bills.outbox.isEmpty)
        try device.bills.setHadNone(true, line: dal, participant: former, bill: bill.id)
        await device.bills.settle()
        #expect(device.server.row("bill_claims", "\(lowered(dal)):\(lowered(former))")?["had_none"] as? Bool == true)

        // Sam marked his own place; a manager may still take it back (whoever may claim for a place unmarks it).
        device.server.put("bill_claims", ["line_id": lowered(dal), "participant_id": lowered(samsPlace), "bill_id": lowered(bill.id),
                                          "parts": 0, "had_none": true])
        await device.bills.refresh(listIDs: [list])
        try device.bills.setHadNone(false, line: dal, participant: samsPlace, bill: bill.id)
        await device.bills.settle()
        #expect(device.server.row("bill_claims", "\(lowered(dal)):\(lowered(samsPlace))")?["had_none"] as? Bool == false)

        // The server's refusal (a place that became someone's account meanwhile) reads as any refusal.
        device.server.intercept = { request in
            guard request.url?.path == "/rest/v1/bill_claims",
                  let body = request.httpBody.flatMap({ try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }),
                  body["had_none"] as? Bool == true else { return nil }
            return stub(403, ["code": "42501", "message": "Only they can say they had none"])
        }
        try device.bills.setHadNone(true, line: dal, participant: jo, bill: bill.id)
        await device.bills.settle()
        device.server.intercept = nil
        #expect(device.bills.lastError?.message == "You can't change this bill.")
        #expect(device.bills.outbox.isEmpty && device.bills.bill(id: bill.id)?.hadNone.contains(BillMath.LinePerson(lineID: dal, participantID: jo)) == false)

        // An editor who doesn't manage the bill marks only their own place.
        let other = UUID(), line = UUID(), myPlace = UUID(), guest = UUID()
        device.server.put("bills", ["id": lowered(other), "list_id": lowered(list), "created_by": sam, "status": "open",
                                    "currency": "GBP", "source": "manual", "mode": "one_paid"])
        device.server.put("bill_lines", ["id": lowered(line), "bill_id": lowered(other), "name": "Naan", "quantity": 2, "total_minor": 600])
        device.server.put("bill_participants", ["id": lowered(myPlace), "bill_id": lowered(other), "user_id": device.me, "kind": "member"])
        device.server.put("bill_participants", ["id": lowered(guest), "bill_id": lowered(other), "name": "Al", "kind": "guest"])
        device.role = "editor"
        await device.bills.refresh(listIDs: [list])
        let samsBill = try #require(device.bills.bill(id: other))
        #expect(!device.bills.canManage(samsBill) && device.bills.canMarkHadNone(for: myPlace, in: samsBill))
        #expect(!device.bills.canMarkHadNone(for: guest, in: samsBill))
        #expect(throws: BillStoreError.forbidden) { try device.bills.setHadNone(true, line: line, participant: guest, bill: other) }
        try device.bills.setHadNone(true, line: line, participant: myPlace, bill: other)
        #expect(device.bills.bill(id: other)?.hadNone == [BillMath.LinePerson(lineID: line, participantID: myPlace)])
        await device.bills.settle()

        // Taking a mark back needs the right to claim for the place: Al's (a manager marked him) isn't this editor's to undo.
        device.server.put("bill_claims", ["line_id": lowered(line), "participant_id": lowered(guest), "bill_id": lowered(other),
                                          "parts": 0, "had_none": true])
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.bill(id: other)?.hadNone.contains(BillMath.LinePerson(lineID: line, participantID: guest)) == true)
        #expect(throws: BillStoreError.forbidden) { try device.bills.setHadNone(false, line: line, participant: guest, bill: other) }
        // A viewer says it of their own place too; someone who has left the list says nothing and takes nothing back.
        device.role = "viewer"
        #expect(device.bills.canMarkHadNone(for: myPlace, in: try #require(device.bills.bill(id: other))))
        device.role = "none"
        let left = try #require(device.bills.bill(id: other))
        #expect(!device.bills.canMarkHadNone(for: myPlace, in: left), "Not on the list any more")
        #expect(throws: BillStoreError.forbidden) { try device.bills.setHadNone(false, line: line, participant: myPlace, bill: other) }
        #expect(device.bills.outbox.isEmpty, "Nothing was queued")
    }

    // MARK: The extras probe (§1.6.3)

    @Test func extrasWaitForTheProbe() async throws {
        #expect(BillWire.extrasProbePath == "/rest/v1/bills?select=receipt_id&id=eq.00000000-0000-0000-0000-000000000000")
        #expect(BillWire.extrasAvailability(status: 200, data: Data("[]".utf8)) == true)
        #expect(BillWire.extrasAvailability(status: 400, data: Data(#"{"code":"42703"}"#.utf8)) == false)
        #expect(BillWire.extrasAvailability(status: 400, data: Data(#"{"code":"PGRST100"}"#.utf8)) == nil)
        #expect(BillWire.extrasAvailability(status: 404, data: Data(#"{"code":"42703"}"#.utf8)) == nil)
        #expect(BillWire.extrasAvailability(status: 503, data: Data()) == nil)

        // Unknown (a 503): no marks, no grocery splits; everything else as before.
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasExtras = nil
        await device.start()
        let probes = device.server.log.filter { $0.method == "GET" }.map { "\($0.path)?\($0.query)" }
        #expect(probes == [BillWire.probePath, BillWire.balancesProbePath, BillWire.extrasProbePath], "After the bills probe")
        #expect(device.bills.isAvailable == true && device.bills.extrasAvailable == nil)
        let list = UUID(), receipt = UUID()
        let bill = try await device.createBill(on: list)
        let mine = try #require(device.bills.myParticipantID(in: bill))
        #expect(!device.bills.canMarkHadNone(for: mine, in: bill) && !device.bills.canSplitReceipts(listID: list))
        #expect(device.bills.canCreate(listID: list))
        device.server.clearLog()
        #expect(throws: BillStoreError.unavailable) { try device.bills.setHadNone(true, line: bill.lines[0].id, participant: mine, bill: bill.id) }
        let (draft, people) = groceryDraft(receipt: receipt, me: device.me)
        #expect(throws: BillStoreError.unavailable) { try device.bills.create(draft: draft, listID: list, people: people, payer: .me, mode: .onePaid) }
        #expect(device.bills.outbox.isEmpty && device.server.writes.isEmpty)

        // Asked again (a bill screen opens): now it has them. Bills and balances had answered already (an M7 server's
        // balances: no) and the extras bind nothing new (whole rows), so the "bills available" path (rebind every channel
        // and pull every list) stays quiet.
        #expect(device.bills.balancesAvailable == false)
        let rebinds = TestBox(0)
        device.bills.onAvailable = { rebinds.value += 1 }
        device.server.hasExtras = true
        device.bills.open(listID: list)
        await device.bills.settle()
        #expect(device.bills.extrasAvailable == true)
        #expect(rebinds.value == 0, "An extras-only answer doesn't rebind or pull everything again")
        #expect(device.bills.canMarkHadNone(for: mine, in: bill) && device.bills.canSplitReceipts(listID: list))
        try device.bills.setHadNone(true, line: bill.lines[0].id, participant: mine, bill: bill.id)
        try device.bills.create(draft: draft, listID: list, people: people, payer: .me, mode: .onePaid)
        await device.bills.settle()
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)
        let asked = device.server.log.filter { $0.path == "/rest/v1/bills" && $0.query.hasPrefix("select=receipt_id") }.count
        device.bills.open(listID: list)
        await device.bills.settle()
        #expect(device.server.log.filter { $0.path == "/rest/v1/bills" && $0.query.hasPrefix("select=receipt_id") }.count == asked,
                "Once a session")
        // The same where balances said yes (an M8 server).
        let m8 = BillDevice()
        defer { m8.remove() }
        m8.server.hasBalances = true
        m8.server.hasExtras = nil
        await m8.start()
        #expect(m8.bills.balancesAvailable == true && m8.bills.extrasAvailable == nil)
        let m8Rebinds = TestBox(0)
        m8.bills.onAvailable = { m8Rebinds.value += 1 }
        m8.server.hasExtras = true
        m8.bills.open(listID: list)
        await m8.bills.settle()
        #expect(m8.bills.extrasAvailable == true && m8Rebinds.value == 0, "Extras alone rebind and pull nothing")

        // A server without 20261107200000: unavailable for the session, never asked again.
        let old = BillDevice()
        defer { old.remove() }
        await old.start()
        #expect(old.bills.extrasAvailable == false)
        old.bills.open(listID: list)
        await old.bills.settle()
        #expect(old.server.log.filter { $0.query.hasPrefix("select=receipt_id") }.count == 1)
        #expect(!old.bills.canSplitReceipts(listID: list))
        // A server without bills has no extras either.
        let none = BillDevice()
        defer { none.remove() }
        none.server.hasBills = false
        await none.start()
        #expect(none.bills.extrasAvailable == false && !none.server.log.contains { $0.query.hasPrefix("select=receipt_id") })
    }

    @Test func signOutForgetsTheExtrasProbe() async throws {
        let device = await extrasDevice()
        defer { device.remove() }
        #expect(device.bills.extrasAvailable == true)
        device.bills.resetForAccountTransition()
        #expect(device.bills.extrasAvailable == nil && device.bills.isAvailable == nil)
        device.server.hasExtras = false
        device.server.clearLog()
        await device.start()
        #expect(device.bills.extrasAvailable == false, "The next account's session asks again")
        #expect(device.server.log.contains { $0.path == "/rest/v1/bills" && $0.query.hasPrefix("select=receipt_id") })
    }

    // MARK: Who added the items (§1.6.4)

    @Test func itemAddersAreAskedFiftyAtATime() async throws {
        let device = BillDevice()
        defer { device.remove() }
        let list = UUID()
        let items = (0..<120).map { _ in UUID() }
        // The server has rows for all but the last five (still waiting to upload); adders are any case.
        let held = Dictionary(uniqueKeysWithValues: items.dropLast(5).enumerated().map { index, id in
            (lowered(id), index % 2 == 0 ? device.me.uppercased() : sam)
        })
        let failAt = TestBox<Int?>(nil)
        let asked = TestBox(0)
        /// The ids of a request's `id=in.(…)`.
        func ids(_ query: String) -> [String] {
            guard let open = query.range(of: "&id=in.("), let close = query.range(of: ")", range: open.upperBound..<query.endIndex) else {
                return []
            }
            return query[open.upperBound..<close.lowerBound].split(separator: ",").map(String.init)
        }
        device.server.intercept = { request in
            guard request.url?.path == "/rest/v1/list_items", let query = request.url?.query else { return nil }
            asked.value += 1
            if asked.value == failAt.value { return stub(503, ["message": "unavailable"]) }
            return stub(200, ids(query).compactMap { id in held[id].map { ["id": id, "user_id": $0] } })
        }
        let adders = try await device.manager.itemAdders(listID: list, itemIDs: items + [items[0]])
        let requests = device.server.log.filter { $0.path == "/rest/v1/list_items" }
        #expect(requests.count == 3, "50, 50, then 20 ids, one after another")
        #expect(requests.map { ids($0.query).count } == [50, 50, 20])
        #expect(requests.flatMap { ids($0.query) } == items.map(lowered), "Each id once, in order")
        #expect(requests.allSatisfy { $0.method == "GET" && $0.timeout == 10 })
        #expect(requests.allSatisfy { $0.query.hasPrefix("select=id,user_id&list_id=eq.\(lowered(list))&id=in.(") })
        #expect(requests[0].query.contains(lowered(items[0])) && !requests[0].query.contains(items[0].uuidString))
        #expect(adders.count == 115 && adders[items[0]] == device.me && adders[items[1]] == sam, "Lowercase accounts")
        #expect(adders[items[119]] == nil, "No row on the server: not yet uploaded")

        // Any failure fails the whole ask (the split then reads no adders); nothing to ask, nothing asked.
        device.server.clearLog()
        asked.value = 0
        failAt.value = 2
        await #expect(throws: SupabaseError.self) { try await device.manager.itemAdders(listID: list, itemIDs: items) }
        #expect(try await device.manager.itemAdders(listID: list, itemIDs: []).isEmpty)
        #expect(device.server.log.filter { $0.path == "/rest/v1/list_items" }.count == 2)
    }
}
