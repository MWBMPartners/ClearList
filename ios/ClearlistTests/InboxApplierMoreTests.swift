//
//  InboxApplierMoreTests.swift
//  ClearlistTests
//
//  The Smart Inbox appliers for the remaining domains (S2-11; CONTRACT sections 8 and 17): `expense.create`,
//  `bill.draft_split` and `list.add_items` apply once, undo by fingerprint and do nothing the second time. An expense and
//  a draft split of one receipt are alternatives (applying one dismisses the other). Shopping items skip a name already
//  on the list and ask which list when none is named. Typed drafts are never applied. A booking in another time zone
//  keeps the day it prints. The flags that keep an item in review show one line each. SwiftData runs in memory; nothing
//  touches the network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

// MARK: - Fixtures

private func id(_ value: UUID = UUID()) -> InboxJSON { .string(value.uuidString.lowercased()) }

private func expense(bill: UUID = UUID(), line: UUID = UUID(), title: String = "Dishoom", amount: Int = 4250) -> InboxJSON {
    ["new_ids": ["bill": id(bill), "line": id(line)], "title": .string(title), "spent_on": "2026-12-10", "currency": "GBP",
     "amount_minor": .number(Double(amount))]
}

private func split(bill: UUID = UUID(), lines: [UUID] = [UUID(), UUID()]) -> InboxJSON {
    ["new_ids": ["bill": id(bill), "lines": .array(lines.map { id($0) })], "merchant": "Dishoom", "billed_on": "2026-12-10", "currency": "GBP",
     "lines": [["name": "House black daal", "quantity": 2, "total_minor": 2400], ["name": "Chai", "total_minor": 650]],
     "service_minor": 305, "tip_minor": 100, "tax_minor": 50, "discount_minor": 200, "total_minor": 3305]
}

private func items(_ names: [String], hint: String? = nil, ids: [UUID]? = nil) -> InboxJSON {
    let allocated = ids ?? names.map { _ in UUID() }
    var object: [String: InboxJSON] = ["new_ids": ["items": .array(allocated.map { id($0) })],
                                       "items": .array(names.map { ["name": .string($0)] })]
    if let hint { object["list_hint"] = .string(hint) }
    return .object(object)
}

@MainActor
private func personalList(_ phone: InboxPhone, _ name: String, _ names: [String] = []) -> ClearList {
    let list = ClearList(name: name, emoji: "🛒", listType: .general)
    list.backupAccountScope = phone.account
    phone.context.insert(list)
    for (index, item) in names.enumerated() {
        let record = ListItem(name: item, sortOrder: index)
        phone.context.insert(record)
        list.items.append(record)
    }
    try? phone.context.save()
    return list
}

@MainActor
private func undo(_ phone: InboxPhone, _ action: UUID) async throws -> InboxUndoReport {
    _ = try await InboxAPI(transport: phone.server).undo(action: action, version: phone.server.actions[action]!.version)
    return try #require(phone.applier.compensate(try phone.row(action)))
}

private func actionRow(kind: String, state: String = "proposed", payload: InboxJSON = [:], match: [String: Any]? = nil) throws -> InboxActionRow {
    var wire: [String: Any] = ["id": UUID().uuidString.lowercased(), "import_id": UUID().uuidString.lowercased(), "kind": kind,
                               "payload": payload.foundation, "state": state, "version": 1]
    if let match { wire["match"] = match }
    return try JSONDecoder().decode(InboxActionRow.self, from: JSONSerialization.data(withJSONObject: wire))
}

// MARK: - Tests

@MainActor
@Suite struct InboxApplierMoreTests {
    // MARK: The payload check

    @Test func theValidatorHoldsTheQuantityBoundsAndTheNewKinds() {
        func receipt(_ quantity: InboxJSON) -> InboxJSON {
            ["new_ids": ["receipt": id(), "items": [id()]], "merchant": "Shop", "purchased_on": "2026-12-10", "currency": "GBP", "total_minor": 100,
             "items": [["name": "Gum", "quantity": quantity, "total_minor": 100]]]
        }
        for ok: InboxJSON in [1, 999] { #expect(InboxPayloads.validate(kind: "receipt.create", payload: receipt(ok)) == nil) }
        for bad: InboxJSON in [0, -1, 1000, 1.5, 1e300] { #expect(InboxPayloads.validate(kind: "receipt.create", payload: receipt(bad)) != nil) }

        var line = split()
        #expect(InboxPayloads.validate(kind: "bill.draft_split", payload: line) == nil)
        line = .object(line.object!.merging(["lines": [["name": "Half a burger", "quantity": 0.5, "total_minor": 100]], "new_ids": ["bill": id(), "lines": [id()]]]) { $1 })
        #expect(InboxPayloads.validate(kind: "bill.draft_split", payload: line) != nil)
        // The same whole-number rule on a bill line: 999 is the most, as in contract.ts (S2-21).
        for (quantity, valid) in [(999, true), (1000, false), (0, false), (1.5, false)] as [(InboxJSON, Bool)] {
            let sized = InboxJSON.object(line.object!.merging(["lines": [["name": "Round", "quantity": quantity, "total_minor": 100]]]) { $1 })
            #expect((InboxPayloads.validate(kind: "bill.draft_split", payload: sized) == nil) == valid)
        }
        #expect(InboxPayloads.validate(kind: "expense.create", payload: expense()) == nil)
        #expect(InboxPayloads.validate(kind: "expense.create", payload: expense(amount: 0)) != nil)
        #expect(InboxPayloads.validate(kind: "list.add_items", payload: items(["Milk"], hint: "Weekly")) == nil)
        // A booking's printed offset is read for the day it keeps.
        #expect(InboxPayloads.printedOffset("2026-12-20T08:00:00+09:00") == 32_400)
        #expect(InboxPayloads.printedOffset("2026-12-20T08:00:00-03:30") == -12_600)
        #expect(InboxPayloads.printedOffset("2026-12-20T08:00:00Z") == 0)
    }

    // MARK: expense.create

    @Test func anExpenseIsAClosedPersonalBillWithOnlyYouAndUndoRemovesIt() async throws {
        let phone = try InboxPhone()
        let bill = UUID(), line = UUID()
        let action = phone.server.addAction(kind: "expense.create", payload: expense(bill: bill, line: line))
        let row = try phone.row(action)

        let result = await phone.applier.apply(row)
        guard case .applied(let created, _, let acknowledged, _) = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(created == 1 && acknowledged && phone.server.actions[action]?.state == "applied")
        let saved = try #require(phone.all(Bill.self).first)
        #expect(phone.all(Bill.self).count == 1 && saved.id == bill)
        #expect(saved.status == "closed" && saved.source == "expense" && saved.listID == nil && saved.merchant == "Dishoom" && saved.billDate == "2026-12-10")
        let lines = try #require(saved.storedLines)
        #expect(lines.count == 1 && lines[0].id == line && lines[0].totalMinor == 4250)
        let people = try #require(saved.storedParticipants)
        #expect(people.count == 1 && people[0].isMe)
        #expect(Set(phone.server.actions[action]?.applied?.keys.map { $0 } ?? []) == [bill.uuidString.lowercased()])

        // The second apply of the same row is a no-op.
        let again = await phone.applier.apply(row)
        #expect(again.outcome == .alreadyApplied && phone.all(Bill.self).count == 1)

        let report = try await undo(phone, action)
        #expect(report.removed == [bill] && report.kept.isEmpty && phone.all(Bill.self).isEmpty)
    }

    @Test func undoKeepsAnExpenseThePersonEdited() async throws {
        let phone = try InboxPhone()
        let bill = UUID()
        let action = phone.server.addAction(kind: "expense.create", payload: expense(bill: bill))
        _ = await phone.applier.apply(try phone.row(action))
        try #require(phone.all(Bill.self).first).merchant = "Dishoom Shoreditch"
        let report = try await undo(phone, action)
        #expect(report.kept == [bill] && report.removed.isEmpty && phone.all(Bill.self).count == 1)
    }

    // MARK: bill.draft_split

    @Test func aDraftSplitIsAnOpenPrivateBillNeverSentAnywhere() async throws {
        let phone = try InboxPhone()
        let bill = UUID(), lines = [UUID(), UUID()]
        let action = phone.server.addAction(kind: "bill.draft_split", payload: split(bill: bill, lines: lines))
        let row = try phone.row(action)

        let result = await phone.applier.apply(row)
        guard case .applied(let created, _, let acknowledged, _) = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(created == 1 && acknowledged)
        let saved = try #require(phone.all(Bill.self).first)
        #expect(saved.id == bill && saved.status == "open" && saved.source == "scan" && saved.listID == nil)
        #expect(saved.merchant == "Dishoom" && saved.billDate == "2026-12-10" && saved.currency == "GBP")
        #expect(saved.serviceMinor == 305 && saved.tipMinor == 100 && saved.taxMinor == 50 && saved.discountMinor == 200 && saved.receiptTotalMinor == 3305)
        let stored = try #require(saved.storedLines).sorted { $0.position < $1.position }
        #expect(stored.map(\.id) == lines && stored.map(\.quantity) == [2, 1] && stored.map(\.totalMinor) == [2400, 650])
        let people = try #require(saved.storedParticipants)
        #expect(people.count == 1 && people[0].isMe && (saved.storedClaims ?? []).isEmpty)
        // Nothing but the inbox's own calls: no share, no invite, no list.
        #expect(Set(phone.server.names) == ["inbox_claim_apply", "inbox_ack_applied"])
        #expect(Set(phone.server.actions[action]?.applied?.keys.map { $0 } ?? []) == [bill.uuidString.lowercased()])

        #expect(await phone.applier.apply(row).outcome == .alreadyApplied)
        #expect(phone.all(Bill.self).count == 1)
        let report = try await undo(phone, action)
        #expect(report.removed == [bill] && phone.all(Bill.self).isEmpty)
    }

    @Test func aSettledDraftSplitIsKeptOnUndo() async throws {
        let phone = try InboxPhone()
        let bill = UUID()
        let action = phone.server.addAction(kind: "bill.draft_split", payload: split(bill: bill))
        _ = await phone.applier.apply(try phone.row(action))
        let settlement = BillSettlement()
        settlement.billID = bill
        phone.context.insert(settlement)
        try phone.context.save()
        let report = try await undo(phone, action)
        #expect(report.kept == [bill] && phone.all(Bill.self).count == 1)
    }

    // MARK: The alternatives rule

    @Test func applyingTheExpenseDismissesTheSplitAndTheOtherWayRound() async throws {
        for expenseFirst in [true, false] {
            let phone = try InboxPhone()
            let bill = UUID()
            let importID = phone.server.addImport()
            let solo = phone.server.addAction(kind: "expense.create", payload: expense(bill: bill), state: expenseFirst ? "approved" : "proposed", importID: importID)
            let shared = phone.server.addAction(kind: "bill.draft_split", payload: split(bill: bill), state: expenseFirst ? "proposed" : "approved", importID: importID)

            let results = await phone.applier.process([try phone.row(solo), try phone.row(shared)])
            let chosen = expenseFirst ? solo : shared, other = expenseFirst ? shared : solo
            #expect(phone.server.actions[chosen]?.state == "applied" && phone.server.actions[other]?.state == "dismissed")
            #expect(results.contains { $0.actionID == other && $0.outcome == .dismissedAlternative })
            #expect(phone.all(Bill.self).count == 1)
        }
    }

    @Test func aBillTheOtherAlternativeMadeDismissesThisActionAndIsNeverAcknowledged() async throws {
        let phone = try InboxPhone()
        let bill = UUID()
        let importID = phone.server.addImport()
        let solo = phone.server.addAction(kind: "expense.create", payload: expense(bill: bill), importID: importID)
        _ = await phone.applier.apply(try phone.row(solo))
        // The split was approved elsewhere meanwhile; this device finds the expense's bill under its `new_ids.bill`.
        let shared = phone.server.addAction(kind: "bill.draft_split", payload: split(bill: bill), importID: importID)
        let claims = phone.server.count("inbox_claim_apply")

        let result = await phone.applier.apply(try phone.row(shared))
        #expect(result.outcome == .dismissedAlternative)
        #expect(phone.server.actions[shared]?.state == "dismissed" && phone.server.actions[shared]?.applied == nil)
        #expect(phone.server.count("inbox_claim_apply") == claims && phone.server.count("inbox_ack_applied") == 1)
        #expect(phone.all(Bill.self).count == 1 && phone.all(Bill.self)[0].status == "closed")
        #expect(!phone.applier.hasMarker(shared, scope: "alice"))
    }

    @Test func theRowShowsAnExpenseAndASplitOfOneBillAsOneChoice() throws {
        let bill = UUID()
        let solo = try actionRow(kind: "expense.create", payload: expense(bill: bill))
        let shared = try actionRow(kind: "bill.draft_split", payload: split(bill: bill))
        let unrelated = try actionRow(kind: "bill.draft_split", payload: split())
        let pairs = InboxSheetModel.alternatives(in: [solo, shared, unrelated])
        #expect(pairs.count == 1 && pairs[0].expense.id == solo.id && pairs[0].split.id == shared.id && pairs[0].bill == bill)
        // Once one is decided, nothing is paired and the dismissed one is hidden.
        var dismissed = shared
        dismissed.state = "dismissed"
        #expect(InboxSheetModel.alternatives(in: [solo, dismissed]).isEmpty && InboxSheetModel.isHiddenAlternative(dismissed))
        #expect(!InboxSheetModel.isHiddenAlternative(solo))
        #expect(InboxSheetModel.destination(solo).contains("expense") && InboxSheetModel.destination(shared).contains("private"))
    }

    // MARK: list.add_items

    @Test func itemsAreAddedToTheNamedListAndANameAlreadyThereIsSkipped() async throws {
        let phone = try InboxPhone()
        let list = personalList(phone, "Weekly Shop", ["Milk", "Crème fraîche"])
        _ = personalList(phone, "Hardware")
        let ids = [UUID(), UUID(), UUID(), UUID()]
        let payload = items(["milk", "CREME FRAICHE", "Eggs", "Bread"], hint: "weekly shop", ids: ids)
        let action = phone.server.addAction(kind: "list.add_items", payload: payload)
        let row = try phone.row(action)

        let result = await phone.applier.apply(row)
        guard case .applied(let created, let duplicates, let acknowledged, _) = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(created == 2 && duplicates == 2 && acknowledged)
        #expect(list.items.map(\.name).sorted() == ["Bread", "Crème fraîche", "Eggs", "Milk"])
        // The acknowledgement lists only what was inserted.
        #expect(Set(phone.server.actions[action]?.applied?.keys.map { $0 } ?? []) == [ids[2].uuidString.lowercased(), ids[3].uuidString.lowercased()])

        #expect(await phone.applier.apply(row).outcome == .alreadyApplied)
        #expect(list.items.count == 4)

        let report = try await undo(phone, action)
        #expect(Set(report.removed) == [ids[2], ids[3]] && report.kept.isEmpty)
        #expect(list.items.filter { !$0.isDeleted }.map(\.name).sorted() == ["Crème fraîche", "Milk"])
    }

    @Test func undoKeepsAnItemThePersonEdited() async throws {
        let phone = try InboxPhone()
        let list = personalList(phone, "Weekly Shop")
        let ids = [UUID()]
        let action = phone.server.addAction(kind: "list.add_items", payload: items(["Eggs"], hint: "Weekly Shop", ids: ids))
        _ = await phone.applier.apply(try phone.row(action))
        try #require(list.items.first).name = "Free-range eggs"
        let report = try await undo(phone, action)
        #expect(report.kept == ids && list.items.count == 1)
    }

    @Test func withNoListNamedTheRowAsksWhichListAndNothingIsWrittenUntilThePersonPicks() async throws {
        let phone = try InboxPhone()
        let weekly = personalList(phone, "Weekly Shop")
        let other = personalList(phone, "Hardware")
        let payload = items(["Eggs", "Bread"])
        let parsed = try InboxPayloads.items(payload)
        let action = phone.server.addAction(kind: "list.add_items", payload: payload)

        // No hint, no pick: sent back to review, nothing claimed or written.
        let first = await phone.applier.apply(try phone.row(action))
        #expect(first.outcome == .sentToReview && phone.server.actions[action]?.state == "proposed")
        #expect(weekly.items.isEmpty && other.items.isEmpty && phone.server.count("inbox_claim_apply") == 0)

        // The row offers the person's lists (never a shared list or a trip).
        let lists = phone.all(ClearList.self)
        let options = InboxListMatcher.options(for: parsed, lists: lists, scope: "alice").map(\.name)
        #expect(options == ["Hardware", "Weekly Shop"])
        guard case .needsAnswer = InboxListMatcher.resolve(parsed, lists: lists, scope: "alice", choice: nil) else { Issue.record("should ask"); return }

        // They pick one, confirm, and it lands there.
        InboxListChoices(defaults: phone.defaults).set(other.id, for: action)
        phone.server.setState(action, "approved")
        let second = await phone.applier.apply(try phone.row(action))
        guard case .applied(let created, _, _, _) = second.outcome else { Issue.record("\(second.outcome)"); return }
        #expect(created == 2 && other.items.count == 2 && weekly.items.isEmpty)
    }

    @Test func aHintNamingSeveralListsStillAsksButOnlyAmongThose() async throws {
        let phone = try InboxPhone()
        _ = personalList(phone, "Party")
        _ = personalList(phone, "party")
        _ = personalList(phone, "Hardware")
        let parsed = try InboxPayloads.items(items(["Cups"], hint: "Party"))
        let lists = phone.all(ClearList.self)
        guard case .needsAnswer = InboxListMatcher.resolve(parsed, lists: lists, scope: "alice", choice: nil) else { Issue.record("should ask"); return }
        #expect(InboxListMatcher.options(for: parsed, lists: lists, scope: "alice").count == 2)
    }

    // MARK: Typed drafts

    @Test func typedDraftsAreNeverAppliedOrConfirmedAndShowOnlyAQuietNote() async throws {
        let phone = try InboxPhone()
        for kind in ["budget.expense", "place.save", "reminder.suggest"] {
            let action = phone.server.addAction(kind: kind, payload: ["anything": true])
            #expect(await phone.applier.apply(try phone.row(action)).outcome == .ignored(.notApplicable))
            let results = await phone.applier.process([try phone.row(action)])
            #expect(results.map(\.outcome) == [.ignored(.notApplicable)])

            let draft = try actionRow(kind: kind, state: "proposed")
            #expect(InboxSheetModel.isSavedForLater(draft))
            let row = InboxRow(id: UUID(), importID: UUID(), outboxItemID: nil, kind: "text", channel: "ios_share", serverStatus: "needs_review",
                               status: nil, title: nil, url: nil, textPreview: nil, capturedAt: nil, lastError: nil, original: nil, actions: [draft])
            #expect(!row.hasProposal)
        }
        #expect(InboxSheetModel.savedForLaterNote == "Saved for later")
        #expect(phone.server.count("inbox_claim_apply") == 0 && phone.all(Bill.self).isEmpty && phone.all(ListItem.self).isEmpty
                && phone.all(AppliedInboxOperation.self).isEmpty)
    }

    // MARK: Time zones

    @Test func aBookingKeepsTheDayAndTimeItsPrintedOffsetSays() async throws {
        let phone = try InboxPhone()
        let tripID = UUID(), planID = UUID()
        // 08:00 in Tokyo is 23:00 the day before in UTC: the plan keeps the 20th, whatever zone the trip is in.
        let payload: InboxJSON = ["new_ids": ["trip": id(tripID), "plans": [id(planID)]],
                                  "new_trip": ["title": "Tokyo", "destination": "Tokyo", "start_date": "2026-12-20", "end_date": "2026-12-23"],
                                  "plans": [["kind": "flight", "title": "JL 44 to Tokyo", "starts_at": "2026-12-20T08:00:00+09:00",
                                             "ends_at": "2026-12-20T11:30:00+09:00", "place": "Haneda"]]]
        let action = phone.server.addAction(kind: "trip.add_plans", payload: payload)
        let result = await phone.applier.apply(try phone.row(action))
        guard case .applied = result.outcome else { Issue.record("\(result.outcome)"); return }
        let plan = try #require(phone.all(ListItem.self).first { $0.id == planID })
        #expect(plan.startAt == ISO8601DateFormatter().date(from: "2026-12-19T23:00:00Z"))
        #expect(plan.endAt == ISO8601DateFormatter().date(from: "2026-12-20T02:30:00Z"))
        #expect(plan.dayDate == "2026-12-20")
        let parsed = try InboxPayloads.trip(payload)
        #expect(parsed.plans[0].startOffset == 32_400 && parsed.plans[0].startsOn == "2026-12-20")
    }

    // MARK: Flags

    @Test func theFlagsThatKeepAnItemInReviewShowOneLineEach() throws {
        let flagged = try actionRow(kind: "trip.add_plans",
                                    match: ["policy_reasons": ["low_evidence", "not_booked"], "flags": ["zone_assumed", "recurrence_ignored", "truncated"]])
        let notes = InboxSheetModel.reviewFlagNotes(flagged)
        #expect(notes.count == 4)
        #expect(notes.contains("Only the first date was added."))
        #expect(notes.contains("This lists an event but doesn't show a booking."))
        #expect(notes.allSatisfy { !$0.contains("\n") })
        // Other reasons say nothing here, and a decided action shows no flag.
        #expect(InboxSheetModel.reviewFlagNotes(try actionRow(kind: "trip.add_plans", match: ["policy_reasons": ["low_evidence"]])).isEmpty)
        var applied = flagged
        applied.state = "applied"
        #expect(InboxSheetModel.reviewFlagNotes(applied).isEmpty)
        #expect(InboxSheetModel.reviewFlagNotes(try actionRow(kind: "trip.add_plans")).isEmpty)
    }

    @Test func fieldsShowTheNewKindsAndEditsToTheirDatesAreChecked() throws {
        let solo = try actionRow(kind: "expense.create", payload: expense())
        let fields = InboxSheetModel.fields(solo)
        #expect(fields.map(\.id) == ["title", "spent_on", "amount"] && fields.first { $0.id == "title" }?.isEditable == true)
        #expect(fields.first { $0.id == "amount" }?.value.contains("42") == true)
        #expect(InboxSheetModel.fields(try actionRow(kind: "bill.draft_split", payload: split())).contains { $0.id == "total" })
        #expect(InboxSheetModel.fields(try actionRow(kind: "list.add_items", payload: items(["Eggs"], hint: "Weekly"))).map(\.id) == ["items.0.name", "list_hint"])
        #expect(throws: InboxEditError.badDate) { try InboxSheetModel.corrected(solo.payload, edits: ["spent_on": "10/12/2026"]) }
        let corrected = try InboxSheetModel.corrected(solo.payload, edits: ["spent_on": "2026-12-11", "title": "Dishoom Covent Garden"])
        #expect(InboxPayloads.validate(kind: "expense.create", payload: corrected) == nil)
    }
}
