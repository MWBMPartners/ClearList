//
//  ReflowTests.swift
//  ClearlistTests
//
//  The re-flow rules (holiday plan M5, docs/plans/designs/M5-trips.md §7): R1...R14 and R16...R18 from
//  TripVectors.json (R15 is `movingKeepsTheTimeOfDay` in TripDaysTests), which Android's ReflowTest reads too.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
@Suite struct ReflowTests {
    /// A vector's time: "HH:mm" local on its day, or a full UTC instant.
    private func epoch(_ text: String, day: String, zone: TimeZone) -> Int {
        if text.contains("T") { return TripTime.epoch(TripVectors.instant(text)) }
        let parts = text.split(separator: ":").compactMap { Int($0) }
        return TripTime.epoch(TripTime.instant(day: day, minute: parts[0] * 60 + parts[1], zone: zone)!)
    }

    private func slot(_ json: [String: Any], day: String, zone: TimeZone) -> PlanSlot {
        PlanSlot(id: json["id"] as! String, sortOrder: json["sort"] as? Int ?? 0,
                 start: (json["start"] as? String).map { epoch($0, day: day, zone: zone) },
                 end: (json["end"] as? String).map { epoch($0, day: day, zone: zone) },
                 duration: json["dur"] as? Int, crossedOut: json["crossed"] as? Bool ?? false)
    }

    /// Runs the vector's change and checks the day after: order, times, the slots to write and where it stopped.
    private func run(_ id: String) {
        let row = TripVectors.rows("reflow").first { $0["id"] as? String == id }!
        let zone = TripVectors.zone(row["zone"] as! String)
        let day = row["day"] as! String
        let enabled = row["enabled"] as! Bool
        var slots = (row["before"] as! [[String: Any]]).map { slot($0, day: day, zone: zone) }
        let op = row["op"] as! [String: Any]
        let result: Reflow.Result
        switch op["kind"] as! String {
        case "change":
            let target = op["changed"] as! String
            let index = slots.firstIndex { $0.id == target }!
            let old = slots[index]
            let set = op["set"] as! [String: Any]
            if let end = set["end"] as? String { slots[index].end = epoch(end, day: day, zone: zone) }
            if let dur = set["dur"] as? Int { slots[index].duration = dur }
            let before = old.planEnd.map { PlanSpan(start: old.start!, end: $0) }
            result = Reflow.apply(day: slots, changed: target, before: before, enabled: enabled, zone: zone)
        case "arrive":
            let arriving = slot(op["slot"] as! [String: Any], day: day, zone: zone)
            slots.append(arriving)
            result = Reflow.apply(day: slots, changed: arriving.id, before: nil, enabled: enabled, zone: zone)
        case "reorder":
            result = Reflow.reorder(day: slots, moving: op["moving"] as! String, to: op["to"] as! Int, enabled: enabled, zone: zone)
        default:
            let ordered = DayOrder.normalize(slots)
            result = Reflow.Result(slots: ordered, changed: Reflow.changedIDs(slots, ordered), stoppedAt: nil)
        }
        let expected = (row["after"] as! [[String: Any]]).map { slot($0, day: day, zone: zone) }
        #expect(result.slots.map(\.id) == expected.map(\.id), "\(id) order")
        for (actual, want) in zip(result.slots, expected) {
            #expect(actual.start == want.start, "\(id) \(want.id) start")
            #expect(actual.end == want.end, "\(id) \(want.id) end")
            #expect(actual.duration == want.duration, "\(id) \(want.id) duration")
            #expect(actual.crossedOut == want.crossedOut, "\(id) \(want.id) crossed out")
        }
        #expect(result.slots.enumerated().allSatisfy { $0.offset == $0.element.sortOrder }, "\(id) sortOrder is the position")
        #expect(result.changed == row["writes"] as! [String], "\(id) writes")
        #expect(result.stoppedAt == row["stoppedAt"] as? String, "\(id) stopped at")
    }

    @Test func laterPlansShiftByTheChangeOnlyWhenTheyOverlap() {
        run("R1")
        run("R2")
        run("R3")
    }

    @Test func turningReflowOffOnlyChangesThePlan() { run("R4") }

    @Test func anArrivingPlanPushesLaterOnesByTheOverlap() { run("R5") }

    @Test func plansThatStartBeforeTheChangeNeverShift() { run("R6") }

    @Test func untimedPlansKeepTheirPositions() {
        run("R7")
        run("R7b")
    }

    @Test func reorderTakesTheSlotAndPushesLaterPlans() {
        run("R8")
        run("R9")
    }

    @Test func reorderWithReflowOffKeepsTheDropOrderOnTies() { run("R10") }

    @Test func plansWithoutLengthsShiftToThePlansEnd() { run("R11") }

    @Test func shiftsNeverCrossMidnight() { run("R12") }

    @Test func crossedOutPlansNeverShift() { run("R13") }

    @Test func shiftsAreRealMinutesAcrossAClockChange() {
        run("R14")
        // A displays 00:30-03:00 (GMT then BST): its end is 90 real minutes after its start.
        let london = TripVectors.zone("Europe/London")
        let start = TripVectors.instant("2026-03-29T00:30:00Z")
        let end = start.addingTimeInterval(90 * 60)
        #expect(TripTime.minuteOfDay(start, zone: london) == 30)
        #expect(TripTime.minuteOfDay(end, zone: london) == 180)
    }

    @Test func everyRowOfThePlanIsCovered() {
        let ids = TripVectors.rows("reflow").map { $0["id"] as! String }
        #expect(ids == ["R1", "R2", "R3", "R4", "R5", "R6", "R7", "R7b", "R8", "R9", "R10", "R11", "R12", "R13", "R14"])
        #expect(TripVectors.rows("shrink").map { $0["id"] as! String } == ["R16", "R17", "R18"])
    }

    // MARK: Shrinking a range (§7.4)

    private func shrink(_ id: String) -> (row: [String: Any], result: StopRange.Shrink) {
        let row = TripVectors.rows("shrink").first { $0["id"] as? String == id }!
        let plans = (row["plans"] as! [[String: Any]]).map { StopRange.PlanDay(id: $0["id"] as! String, dayDate: $0["day"] as? String) }
        let result = StopRange.shrink(oldDays: row["oldDays"] as! [String], newDays: row["newDays"] as! [String], plans: plans)
        #expect(result.removedDays == row["removed"] as! [String], "\(id) removed days")
        #expect(result.moved.map(\.id) == row["moved"] as! [String], "\(id) moved")
        #expect(result.toast == row["toast"] as? String, "\(id) toast")
        return (row, result)
    }

    @Test func shrinkingARangeMovesPlansToIdeasWithUndo() {
        let (row, result) = shrink("R16")
        // Undo puts each moved plan back on the day it had.
        let original = (row["plans"] as! [[String: Any]]).reduce(into: [String: String]()) { $0[$1["id"] as! String] = $1["day"] as? String }
        for plan in result.moved { #expect(plan.dayDate == original[plan.id]!) }
    }

    @Test func movingARangeSendsTheDroppedDaysPlansToIdeas() { _ = shrink("R17") }

    @Test func growingARangeMovesNothing() { _ = shrink("R18") }

    @Test func theToastReadsOnePlanOrMany() {
        #expect(StopRange.movedToIdeas(1) == "Moved 1 plan to Ideas")
        #expect(StopRange.movedToIdeas(2) == "Moved 2 plans to Ideas")
    }
}
