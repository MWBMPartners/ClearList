//
//  TripPlanEditsSetTimeTests.swift
//  ClearlistTests
//
//  The one rule that sets a plan's time from the card, "Set Time…" and Item Details (F2,
//  docs/plans/designs/F2-fewer-taps-itineraries.md §4.1). Android: `core/features-logic` `TripPlanEditsSetTimeTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let london = TimeZone(identifier: "Europe/London")!
private let day = "2026-06-02"
private let days = ["2026-06-01", "2026-06-02", "2026-06-03"]

private func at(_ day: String, _ minute: Int) -> Date { TripTime.instant(day: day, minute: minute, zone: london)! }

@MainActor
@Suite struct TripPlanEditsSetTimeTests {
    private func makeStop() throws -> (ModelContext, ClearList) {
        let container = try inMemory(ClearList.self, ListItem.self)
        let context = ModelContext(container)
        let stop = ClearList(name: "London", emoji: "🧭")
        stop.layout = TripLayout.itinerary
        stop.eventDate = TripTime.noon(day: "2026-06-01", zone: london)
        stop.eventEndDate = TripTime.noon(day: "2026-06-03", zone: london)
        context.insert(stop)
        return (context, stop)
    }

    private func add(_ draft: PlanDraft, day: String?, to stop: ClearList, in context: ModelContext) -> ListItem {
        TripPlanEdits.addPlan(draft, day: day, to: stop, days: days, zone: london, in: context)!
    }

    @Test func aTimedPlanKeepsItsDayAndEndOffset() throws {
        let (context, stop) = try makeStop()
        let plan = add(PlanDraft(name: "Museum", startMinute: 600), day: day, to: stop, in: context)
        plan.endAt = at(day, 690)
        TripPlanEdits.setTime(plan, minute: 14 * 60, in: stop, zone: london, enabled: true)
        #expect(plan.dayDate == day)
        #expect(plan.startAt == at(day, 840))
        #expect(plan.endAt == at(day, 930))
    }

    @Test func aTimedPlanReflowsLaterPlans() throws {
        let (context, stop) = try makeStop()
        let x = add(PlanDraft(name: "X", startMinute: 540, durationMinutes: 60), day: day, to: stop, in: context)
        let y = add(PlanDraft(name: "Y", startMinute: 660, durationMinutes: 60), day: day, to: stop, in: context)
        // X moves to 10:30 for an hour; Y (11:00) now starts inside it, so it moves to 11:30.
        TripPlanEdits.setTime(x, minute: 630, in: stop, zone: london, enabled: true)
        #expect(x.startAt == at(day, 630))
        #expect(y.startAt == at(day, 690))
        #expect(TripPlanEdits.plans(of: stop, on: day).map(\.name) == ["X", "Y"])
    }

    @Test func anUntimedPlanStartsOnItsDay() throws {
        let (context, stop) = try makeStop()
        let plan = add(PlanDraft(name: "Gelato"), day: day, to: stop, in: context)
        TripPlanEdits.setTime(plan, minute: 15 * 60, in: stop, zone: london, anchorDay: "2026-06-01", enabled: true)
        #expect(plan.startAt == at(day, 900))
        #expect(plan.endAt == nil)
        // In Ideas the time is remembered on the anchor day.
        let idea = add(PlanDraft(name: "Opera"), day: nil, to: stop, in: context)
        TripPlanEdits.setTime(idea, minute: 20 * 60, in: stop, zone: london, anchorDay: "2026-06-01", enabled: true)
        #expect(idea.dayDate == nil)
        #expect(idea.startAt == at("2026-06-01", 1200))
        // Without an anchor an idea has nowhere to keep the time.
        let other = add(PlanDraft(name: "Walk"), day: nil, to: stop, in: context)
        TripPlanEdits.setTime(other, minute: 600, in: stop, zone: london, enabled: true)
        #expect(other.startAt == nil)
    }

    @Test func nilClearsAllThreeAndNormalises() throws {
        let (context, stop) = try makeStop()
        let a = add(PlanDraft(name: "A", startMinute: 600, durationMinutes: 90), day: day, to: stop, in: context)
        let b = add(PlanDraft(name: "B", startMinute: 540), day: day, to: stop, in: context)
        b.endAt = at(day, 570)
        TripPlanEdits.setTime(a, minute: nil, in: stop, zone: london, enabled: true)
        #expect(a.startAt == nil && a.endAt == nil && a.durationMinutes == nil)
        #expect(a.dayDate == day)
        // The day's order is normalised: sort orders are 0…n−1 again.
        #expect(TripPlanEdits.plans(of: stop, on: day).map(\.sortOrder).sorted() == [0, 1])
    }

    @Test func eachCardKnowsItsPlaceInItsOwnDay() throws {
        let (context, stop) = try makeStop()
        let a = add(PlanDraft(name: "A", startMinute: 540), day: day, to: stop, in: context)
        let b = add(PlanDraft(name: "B", startMinute: 600), day: day, to: stop, in: context)
        let c = add(PlanDraft(name: "C", startMinute: 660), day: day, to: stop, in: context)
        let alone = add(PlanDraft(name: "D"), day: days[2], to: stop, in: context)
        let idea = add(PlanDraft(name: "E"), day: nil, to: stop, in: context)
        let cards = TripPlanOps(context: context, stop: stop, lists: [stop]).cardActions(days: days)
        func can(_ item: ListItem) -> [Bool] {
            let actions = cards(item) {}
            return [actions.moveEarlier != nil, actions.moveLater != nil, actions.setTime != nil]
        }
        #expect(can(a) == [false, true, true])
        #expect(can(b) == [true, true, true])
        #expect(can(c) == [true, false, true])
        #expect(can(alone) == [false, false, true])
        #expect(can(idea) == [false, false, false])
        #expect(cards(a) {}.stops.isEmpty && cards(a) {}.days == days)
    }
}
