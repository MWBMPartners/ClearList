//
//  InboxReconcileApplyTests.swift
//  ClearlistTests
//
//  The reconciling Smart Inbox actions on this device (S2-04; CONTRACT section 8): `trip.update_plans`,
//  `trip.cancel_plans` and `receipt.refund`. Guarded field changes, a start and end that move together, a
//  cancellation that marks and never deletes, a refund line with a guarded total, an undo that puts back only
//  what is untouched, a missing target that goes to review, and a second apply that does nothing. The Swift
//  guard also runs the shared cases (InboxReconcileGuardCases.json, identical to
//  supabase/tests/inbox-reconcile-guard-cases.json) that `applyGuarded` and `compensateGuarded` pass.
//  SwiftData runs in memory; nothing touches the network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

// MARK: - Fixtures

private func id(_ value: UUID = UUID()) -> InboxJSON { .string(value.uuidString.lowercased()) }

private struct Trip {
    var actionID: UUID
    var planIDs: [UUID]
}

private let flight: InboxJSON = ["kind": "flight", "title": "BA 501 to Lisbon", "starts_at": "2026-12-20T09:30:00+00:00",
                                  "ends_at": "2026-12-20T12:45:00+00:00", "place": "Heathrow", "reference": "QX7RTZ"]
private let hotel: InboxJSON = ["kind": "hotel", "title": "Hotel Avenida", "start_date": "2026-12-20", "end_date": "2026-12-23",
                                 "place": "Lisbon", "reference": "HTL-99"]

private func change(_ field: String, _ from: InboxJSON, _ to: InboxJSON) -> InboxJSON { ["field": .string(field), "from": from, "to": to] }

@MainActor
private func filedTrip(_ phone: InboxPhone, plans: [InboxJSON] = [flight, hotel]) async throws -> Trip {
    let planIDs = plans.map { _ in UUID() }
    let payload: InboxJSON = ["new_ids": ["trip": id(), "plans": .array(planIDs.map { id($0) })],
                              "new_trip": ["title": "Lisbon", "destination": "Lisbon", "start_date": "2026-12-20", "end_date": "2026-12-23"],
                              "plans": .array(plans)]
    let action = phone.server.addAction(kind: "trip.add_plans", payload: payload)
    let result = await phone.applier.apply(try phone.row(action))
    guard case .applied = result.outcome else { throw InboxPayloadError(reason: "the trip didn't apply: \(result.outcome)") }
    return Trip(actionID: action, planIDs: planIDs)
}

@MainActor
private func update(_ phone: InboxPhone, _ trip: Trip, plan: Int, _ changes: [InboxJSON]) -> (id: UUID, payload: InboxJSON) {
    let payload: InboxJSON = ["new_ids": [:], "target": ["action": id(trip.actionID)],
                              "plans": [["id": id(trip.planIDs[plan]), "changes": .array(changes)]]]
    return (phone.server.addAction(kind: "trip.update_plans", payload: payload), payload)
}

@MainActor
private func filedReceipt(_ phone: InboxPhone) async throws -> (action: UUID, receipt: UUID) {
    let receipt = UUID()
    let payload: InboxJSON = ["new_ids": ["receipt": id(receipt), "items": [id()]], "merchant": "Corner Shop", "purchased_on": "2026-12-01",
                              "currency": "GBP", "total_minor": 5000, "items": [["name": "Kettle", "total_minor": 5000]]]
    let action = phone.server.addAction(kind: "receipt.create", payload: payload)
    let result = await phone.applier.apply(try phone.row(action))
    guard case .applied = result.outcome else { throw InboxPayloadError(reason: "the receipt didn't apply") }
    return (action, receipt)
}

@MainActor
private func refund(_ phone: InboxPhone, _ filed: (action: UUID, receipt: UUID), line: UUID = UUID(), totalChange: Bool = true) -> UUID {
    var payload: [String: InboxJSON] = ["new_ids": ["line": id(line)], "target": ["action": id(filed.action), "receipt": id(filed.receipt)],
                                        "currency": "GBP", "amount_minor": 1250, "refunded_on": "2026-12-10"]
    if totalChange { payload["changes"] = [change("total_minor", 5000, 3750)] }
    return phone.server.addAction(kind: "receipt.refund", payload: .object(payload))
}

@MainActor
private func plan(_ phone: InboxPhone, _ id: UUID) throws -> ListItem { try #require(phone.all(ListItem.self).first { $0.id == id }) }

@MainActor
private func undo(_ phone: InboxPhone, _ action: UUID) async throws -> InboxUndoReport {
    _ = try await InboxAPI(transport: phone.server).undo(action: action, version: phone.server.actions[action]!.version)
    return try #require(phone.applier.compensate(try phone.row(action)))
}

private func instant(_ text: String) -> Date { ISO8601DateFormatter().date(from: text)! }

// MARK: - Tests

@MainActor
@Suite struct InboxReconcileApplyTests {
    @Test func aGuardedUpdateAppliesOnlyUnchangedFields() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone)
        try plan(phone, trip.planIDs[0]).placeName = "Terminal 2"  // the person's own edit
        let action = update(phone, trip, plan: 0, [change("title", "BA 501 to Lisbon", "BA 501 (gate B7)"), change("place", "Heathrow", "Heathrow T5")])

        let result = await phone.applier.apply(try phone.row(action.id))
        guard case .applied(_, _, let acknowledged, _) = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(acknowledged && phone.server.actions[action.id]?.state == "applied" && phone.server.actions[action.id]?.applied == [:])
        let flightPlan = try plan(phone, trip.planIDs[0])
        #expect(flightPlan.name == "BA 501 (gate B7)")
        #expect(flightPlan.placeName == "Terminal 2")
        let report = try #require(InboxReconcileReports(defaults: phone.defaults, scope: "alice").report(for: action.id))
        #expect(report.applied[trip.planIDs[0].uuidString.lowercased()] == ["title"])
        #expect(report.kept[trip.planIDs[0].uuidString.lowercased()] == ["place"])
        let notes = InboxSheetModel.reconcileNotes(report, names: [trip.planIDs[0].uuidString.lowercased(): "BA 501 (gate B7)"])
        #expect(notes == ["Kept your edit to the place of BA 501 (gate B7)."])
    }

    @Test func theStartAndEndMoveTogether() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone)
        // A timed plan: both ends move.
        let timed = update(phone, trip, plan: 0, [change("starts_at", "2026-12-20T09:30:00Z", "2026-12-20T11:00:00Z"),
                                                  change("ends_at", "2026-12-20T12:45:00Z", "2026-12-20T14:15:00Z")])
        _ = await phone.applier.apply(try phone.row(timed.id))
        let flightPlan = try plan(phone, trip.planIDs[0])
        #expect(flightPlan.startAt == instant("2026-12-20T11:00:00Z") && flightPlan.endAt == instant("2026-12-20T14:15:00Z"))

        // A day-only plan: the start day and the end day move; no time is invented.
        let days = update(phone, trip, plan: 1, [change("start_date", "2026-12-20", "2026-12-21"), change("end_date", "2026-12-23", "2026-12-24")])
        _ = await phone.applier.apply(try phone.row(days.id))
        let stay = try plan(phone, trip.planIDs[1])
        #expect(stay.dayDate == "2026-12-21" && stay.notes == "Until 2026-12-24" && stay.startAt == nil && stay.endAt == nil)
    }

    @Test func aStartIsKeptWholeWhenOnePartWasEdited() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone)
        try plan(phone, trip.planIDs[0]).startAt = instant("2026-12-20T20:00:00Z")  // the person moved it
        let action = update(phone, trip, plan: 0, [change("starts_at", "2026-12-20T09:30:00Z", .null), change("start_date", .null, "2026-12-20")])
        _ = await phone.applier.apply(try phone.row(action.id))
        let flightPlan = try plan(phone, trip.planIDs[0])
        #expect(flightPlan.startAt == instant("2026-12-20T20:00:00Z"))  // neither half moved
        let report = try #require(InboxReconcileReports(defaults: phone.defaults, scope: "alice").report(for: action.id))
        #expect(report.kept[trip.planIDs[0].uuidString.lowercased()] == ["starts_at", "start_date"] && report.applied.isEmpty)
    }

    @Test func aCancelMarksAndNeverDeletes() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone)
        let payload: InboxJSON = ["new_ids": [:], "target": ["action": id(trip.actionID)],
                                  "plans": [["id": id(trip.planIDs[0]), "title": "BA 501"], ["id": id(trip.planIDs[1])]],
                                  "refund": ["amount_minor": 12000, "currency": "GBP"]]
        let action = phone.server.addAction(kind: "trip.cancel_plans", payload: payload)
        let result = await phone.applier.apply(try phone.row(action))
        guard case .applied = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(phone.all(ListItem.self).count == 2)
        #expect(try plan(phone, trip.planIDs[0]).isCrossedOut && plan(phone, trip.planIDs[1]).isCrossedOut)
        #expect(try plan(phone, trip.planIDs[0]).name == "BA 501 to Lisbon")  // nothing else touched

        // Undo un-cancels, and only what the apply cancelled.
        let report = try await undo(phone, action)
        #expect(report.kept.isEmpty)
        #expect(try !plan(phone, trip.planIDs[0]).isCrossedOut && !plan(phone, trip.planIDs[1]).isCrossedOut)
        #expect(phone.all(ListItem.self).count == 2)
    }

    @Test func aPlanCancelledBeforeStaysCancelledAfterUndo() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone)
        try plan(phone, trip.planIDs[1]).setCrossedOut(true, by: nil)  // the person crossed it out already
        let payload: InboxJSON = ["new_ids": [:], "target": ["action": id(trip.actionID)],
                                  "plans": [["id": id(trip.planIDs[0])], ["id": id(trip.planIDs[1])]]]
        let action = phone.server.addAction(kind: "trip.cancel_plans", payload: payload)
        _ = await phone.applier.apply(try phone.row(action))
        let report = try #require(InboxReconcileReports(defaults: phone.defaults, scope: "alice").report(for: action))
        #expect(report.cancelled == [trip.planIDs[0].uuidString.lowercased()] && report.alreadyCancelled == [trip.planIDs[1].uuidString.lowercased()])
        _ = try await undo(phone, action)
        #expect(try !plan(phone, trip.planIDs[0]).isCrossedOut)
        #expect(try plan(phone, trip.planIDs[1]).isCrossedOut)
    }

    @Test func aRefundAddsALineAndAGuardedTotal() async throws {
        let phone = try InboxPhone()
        let filed = try await filedReceipt(phone)
        let line = UUID()
        let action = refund(phone, filed, line: line)
        let result = await phone.applier.apply(try phone.row(action))
        guard case .applied(let created, _, let acknowledged, _) = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(created == 1 && acknowledged)
        let receipt = try #require(phone.all(Receipt.self).first)
        #expect(receipt.uniqueItems.count == 2 && abs(receipt.total - 37.5) < 0.001)
        let added = try #require(receipt.uniqueItems.first { $0.id == line })
        #expect(abs(added.totalPrice + 12.5) < 0.001 && added.name == "Refund on 2026-12-10")
        #expect(phone.server.actions[action]?.applied?.keys.map { $0 } == [line.uuidString.lowercased()])

        // A total the person edited is kept; the line still goes in.
        let edited = try await filedReceipt(phone)
        try #require(phone.all(Receipt.self).first { $0.id == edited.receipt }).total = 48
        let second = refund(phone, edited)
        _ = await phone.applier.apply(try phone.row(second))
        let other = try #require(phone.all(Receipt.self).first { $0.id == edited.receipt })
        #expect(other.uniqueItems.count == 2 && other.total == 48)
        #expect(InboxReconcileReports(defaults: phone.defaults, scope: "alice").report(for: second)?.total == "kept")
    }

    @Test func undoRestoresOnlyUntouchedFields() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone)
        let action = update(phone, trip, plan: 0, [change("title", "BA 501 to Lisbon", "BA 501 (gate B7)"), change("place", "Heathrow", "Heathrow T5")])
        _ = await phone.applier.apply(try phone.row(action.id))
        try plan(phone, trip.planIDs[0]).name = "My flight home"  // edited after the apply

        let report = try await undo(phone, action.id)
        let flightPlan = try plan(phone, trip.planIDs[0])
        #expect(flightPlan.name == "My flight home")  // kept
        #expect(flightPlan.placeName == "Heathrow")  // restored
        #expect(report.kept == [trip.planIDs[0]])
        #expect(phone.applier.compensate(try phone.row(action.id)) == nil)  // once
    }

    @Test func undoOfARefundRemovesItsLineAndRestoresTheTotal() async throws {
        let phone = try InboxPhone()
        let filed = try await filedReceipt(phone)
        let line = UUID()
        let action = refund(phone, filed, line: line)
        _ = await phone.applier.apply(try phone.row(action))
        let report = try await undo(phone, action)
        let receipt = try #require(phone.all(Receipt.self).first)
        #expect(report.removed == [line] && receipt.uniqueItems.count == 1 && abs(receipt.total - 50) < 0.001)

        // An edited line, or an edited total, stays.
        let again = try await filedReceipt(phone)
        let second = refund(phone, again, line: UUID())
        _ = await phone.applier.apply(try phone.row(second))
        let target = try #require(phone.all(Receipt.self).first { $0.id == again.receipt })
        target.total = 40
        try #require(target.uniqueItems.first { $0.totalPrice < 0 }).name = "Refund (shop credit)"
        let kept = try await undo(phone, second)
        #expect(kept.removed.isEmpty && kept.kept.count == 2 && target.uniqueItems.count == 2 && target.total == 40)
    }

    @Test func aMissingTargetGoesToReviewAndNothingIsRecreated() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone, plans: [flight])
        phone.all(ListItem.self).forEach { phone.context.delete($0) }
        try phone.context.save()
        let action = update(phone, trip, plan: 0, [change("title", "BA 501 to Lisbon", "BA 502")])

        let result = await phone.applier.apply(try phone.row(action.id))
        #expect(result.outcome == .sentToReview)
        #expect(phone.server.actions[action.id]?.state == "proposed")
        #expect(phone.server.count("inbox_claim_apply") == 1)  // the trip's own claim only
        #expect(phone.all(ListItem.self).isEmpty && !phone.applier.hasMarker(action.id, scope: "alice"))
        let held = try phone.row(action.id)
        #expect(InboxReconcileReports(defaults: phone.defaults, scope: "alice").report(for: action.id)?.review == InboxReconcileWriter.plansGone)
        #expect(InboxReconcileReports.holdsForReview(held, defaults: phone.defaults))
    }

    @Test func aTargetNotAppliedHereLeavesTheActionUnclaimed() async throws {
        let phone = try InboxPhone()
        let payload: InboxJSON = ["new_ids": [:], "target": ["action": id()],
                                  "plans": [["id": id(), "changes": [change("title", "A", "B")]]]]
        let action = phone.server.addAction(kind: "trip.update_plans", payload: payload)
        let result = await phone.applier.apply(try phone.row(action))
        #expect(result.outcome == .ignored(.targetNotApplied))
        #expect(phone.server.actions[action]?.state == "approved" && phone.server.calls.isEmpty)
    }

    @Test func aSecondApplyIsANoOp() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone)
        let action = update(phone, trip, plan: 0, [change("title", "BA 501 to Lisbon", "BA 502")])
        let row = try phone.row(action.id)
        _ = await phone.applier.apply(row)
        try plan(phone, trip.planIDs[0]).name = "Mine"
        let second = await phone.applier.apply(row)
        #expect(second.outcome == .alreadyApplied)
        #expect(try plan(phone, trip.planIDs[0]).name == "Mine")

        let filed = try await filedReceipt(phone)
        let refundRow = try phone.row(refund(phone, filed))
        _ = await phone.applier.apply(refundRow)
        let again = await phone.applier.apply(refundRow)
        #expect(again.outcome == .alreadyApplied)
        #expect(try #require(phone.all(Receipt.self).first).uniqueItems.count == 2)

        // Even a replay that reaches the writer (the marker lost) changes nothing: the line and the new value are done.
        let parsed = try InboxReconcilePayloads.parse(.receiptRefund, refundRow.payload)
        let allowed = try #require(InboxReconcileWriter.allowedIDs(parsed, defaults: phone.defaults, scope: "alice"))
        let outcome = InboxReconcileWriter.write(parsed, allowed: allowed, scope: "alice", in: phone.context)
        #expect(outcome.created == 0 && outcome.already == 1)
        #expect(try #require(phone.all(Receipt.self).first).uniqueItems.count == 2)
    }

    @Test func aPayloadTheServerWouldRefuseIsRefusedHere() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone)
        let target: InboxJSON = ["action": id(trip.actionID)]
        let planID = id(trip.planIDs[0])
        let bad: [(String, InboxJSON)] = [
            ("trip.update_plans", ["new_ids": [:], "target": target, "plans": [["id": planID, "changes": [change("title", "A", "A")]]]]),
            ("trip.update_plans", ["new_ids": [:], "target": target, "plans": [["id": planID, "changes": [change("title", "A", .null)]]]]),
            ("trip.update_plans", ["new_ids": [:], "target": target, "plans": [["id": planID, "changes": [change("starts_at", .null, "2026-12-20T09:30:00Z"), change("start_date", .null, "2026-12-20")]]]]),
            ("trip.update_plans", ["new_ids": [:], "target": target, "plans": [["id": planID, "changes": [change("reference", "A", "B")]]]]),
            ("trip.update_plans", ["new_ids": [:], "target": target, "owner_id": "x", "plans": [["id": planID, "changes": [change("title", "A", "B")]]]]),
            ("trip.cancel_plans", ["new_ids": [:], "target": target, "plans": [["id": planID], ["id": planID]]]),
            ("trip.cancel_plans", ["new_ids": [:], "target": target, "plans": [["id": planID]], "refund": ["amount_minor": 0, "currency": "GBP"]]),
            ("receipt.refund", ["new_ids": ["line": id()], "target": ["action": id()], "currency": "GBP", "amount_minor": 100]),
            ("receipt.refund", ["new_ids": ["line": id()], "target": ["action": id(), "receipt": id()], "currency": "gbp", "amount_minor": 100]),
            ("receipt.refund", ["new_ids": ["line": id()], "target": ["action": id(), "receipt": id()], "currency": "GBP", "amount_minor": 100,
                                "changes": [change("total_minor", 100, 100)]]),
        ]
        for (kind, payload) in bad {
            let action = phone.server.addAction(kind: kind, payload: payload)
            let result = await phone.applier.apply(try phone.row(action))
            guard case .invalidPayload = result.outcome else { Issue.record("\(kind) was not refused: \(result.outcome)"); continue }
            #expect(phone.server.actions[action]?.state == "approved")
        }
    }

    // MARK: Only what the target action made (P1-L1)

    @Test func anUpdateNamingAPlanTheTargetNeverMadeGoesToReviewAndTouchesNothing() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone, plans: [flight])
        let mine = phone.makeTrip("Mine", place: nil, from: "2026-12-20", to: "2026-12-22", plan: (name: "BA 501 to Lisbon", ref: "OWN123"))
        let foreign = try #require(mine.items.first)
        let payload: InboxJSON = ["new_ids": [:], "target": ["action": id(trip.actionID)],
                                  "plans": [["id": id(foreign.id), "changes": [change("title", "BA 501 to Lisbon", "Hijacked")]]]]
        let action = phone.server.addAction(kind: "trip.update_plans", payload: payload)
        let result = await phone.applier.apply(try phone.row(action))
        #expect(result.outcome == .sentToReview)
        #expect(foreign.name == "BA 501 to Lisbon")
        #expect(InboxReconcileReports(defaults: phone.defaults, scope: "alice").report(for: action)?.review == InboxReconcileWriter.notTheirs)
        #expect(!phone.applier.hasMarker(action, scope: "alice"))
        // A cancellation of it is held the same way.
        let cancel = phone.server.addAction(kind: "trip.cancel_plans", payload: ["new_ids": [:], "target": ["action": id(trip.actionID)], "plans": [["id": id(foreign.id)]]])
        #expect(await phone.applier.apply(try phone.row(cancel)).outcome == .sentToReview)
        #expect(foreign.crossedOutAt == nil)
    }

    @Test func aTargetThisDeviceNeverRecordedGoesToReview() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone, plans: [flight])
        InboxAppliedLedger(defaults: phone.defaults, scope: "alice").clear(trip.actionID)
        let action = update(phone, trip, plan: 0, [change("title", "BA 501 to Lisbon", "BA 502")])
        #expect(await phone.applier.apply(try phone.row(action.id)).outcome == .sentToReview)
        #expect(try plan(phone, trip.planIDs[0]).name == "BA 501 to Lisbon")
    }

    @Test func aTripSharedSinceTheFilingIsNeverChangedByItself() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone, plans: [flight])
        for list in phone.all(ClearList.self) { list.isSharedRemotely = true }
        try phone.context.save()
        let action = update(phone, trip, plan: 0, [change("title", "BA 501 to Lisbon", "BA 502")])
        #expect(await phone.applier.apply(try phone.row(action.id)).outcome == .sentToReview)
        #expect(InboxReconcileReports(defaults: phone.defaults, scope: "alice").report(for: action.id)?.review == InboxReconcileWriter.notPersonal)
        #expect(try plan(phone, trip.planIDs[0]).name == "BA 501 to Lisbon")
    }

    @Test func theWriterItselfSkipsWhatTheTargetDidNotMakeWhateverThePayloadSays() async throws {
        let phone = try InboxPhone()
        let trip = try await filedTrip(phone, plans: [flight, hotel])
        let action = update(phone, trip, plan: 1, [change("title", "Hotel Avenida", "Elsewhere")])
        let parsed = try InboxReconcilePayloads.parse(.tripUpdatePlans, action.payload)
        // Only the flight is allowed: the hotel's change is counted as missing and not written.
        let outcome = InboxReconcileWriter.write(parsed, allowed: [trip.planIDs[0].uuidString.lowercased()], scope: "alice", in: phone.context)
        #expect(outcome.report.missing == [trip.planIDs[1].uuidString.lowercased()] && outcome.report.applied.isEmpty)
        #expect(try plan(phone, trip.planIDs[1]).name == "Hotel Avenida")
        // And with nothing allowed, nothing changes at all.
        let none = InboxReconcileWriter.write(parsed, allowed: [], scope: "alice", in: phone.context)
        #expect(none.report.applied.isEmpty)
        #expect(try plan(phone, trip.planIDs[1]).name == "Hotel Avenida")
    }

    @Test func aRefundNamingAnotherReceiptGoesToReview() async throws {
        let phone = try InboxPhone()
        let filed = try await filedReceipt(phone)
        let other = Receipt(storeName: "Elsewhere", total: 10)
        phone.context.insert(other)
        try phone.context.save()
        let payload: InboxJSON = ["new_ids": ["line": id()], "target": ["action": id(filed.action), "receipt": id(other.id)],
                                  "currency": "GBP", "amount_minor": 100]
        let action = phone.server.addAction(kind: "receipt.refund", payload: payload)
        #expect(await phone.applier.apply(try phone.row(action)).outcome == .sentToReview)
        #expect(other.items.isEmpty && other.total == 10)
    }

    // MARK: The guard equals the server's

    @Test func theSwiftGuardEqualsApplyGuardedOnSharedCases() throws {
        let cases = try GuardCases.load()
        #expect(cases.apply.count >= 10 && cases.compensate.count >= 5)
        for item in cases.apply {
            let out = InboxGuard.apply(item.record, item.changes)
            #expect(out.record == item.expectRecord, "\(item.name)")
            #expect(out.applied == item.expectLists["applied"] && out.already == item.expectLists["already"] && out.kept == item.expectLists["kept"], "\(item.name)")
        }
        for item in cases.compensate {
            let out = InboxGuard.compensate(item.record, item.changes)
            #expect(out.record == item.expectRecord, "\(item.name)")
            #expect(out.restored == item.expectLists["restored"] && out.kept == item.expectLists["kept"], "\(item.name)")
        }
    }
}

// MARK: - The shared guard cases

private final class GuardCasesBundleToken {}

private struct GuardCase {
    var name: String
    var record: InboxGuard.Record
    var changes: [InboxGuard.Change]
    var expectRecord: InboxGuard.Record
    var expectLists: [String: [String]]
}

private enum GuardCases {
    static func value(_ any: Any?) -> InboxGuard.Value? {
        if let text = any as? String { return .text(text) }
        if let number = any as? NSNumber, !(any is NSNull) { return .number(number.intValue) }
        return nil
    }

    static func record(_ any: Any?) -> InboxGuard.Record {
        var out: InboxGuard.Record = [:]
        for (key, raw) in (any as? [String: Any]) ?? [:] { if let v = value(raw) { out[key] = v } }
        return out
    }

    static func parse(_ rows: [[String: Any]], lists: [String]) -> [GuardCase] {
        rows.map { row in
            let changes = (row["changes"] as! [[String: Any]]).map {
                InboxGuard.Change(field: $0["field"] as! String, from: value($0["from"]), to: value($0["to"]))
            }
            let expect = row["expect"] as! [String: Any]
            return GuardCase(name: row["name"] as! String, record: record(row["record"]), changes: changes, expectRecord: record(expect["record"]),
                             expectLists: Dictionary(uniqueKeysWithValues: lists.map { ($0, expect[$0] as! [String]) }))
        }
    }

    static func load() throws -> (apply: [GuardCase], compensate: [GuardCase]) {
        let url = Bundle(for: GuardCasesBundleToken.self).url(forResource: "InboxReconcileGuardCases", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("InboxReconcileGuardCases.json")
        let root = try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        return (parse(root["apply"] as! [[String: Any]], lists: ["applied", "already", "kept"]),
                parse(root["compensate"] as! [[String: Any]], lists: ["restored", "kept"]))
    }
}
