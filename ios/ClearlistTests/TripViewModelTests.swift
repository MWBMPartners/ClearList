//
//  TripViewModelTests.swift
//  ClearlistTests
//
//  The words and small rules behind the trip screens (holiday plan M5, docs/plans/designs/M5-trips.md §6.3-6.5, §9.1):
//  day headers and chips, plan labels, overlap and free-time notes, the add bar's target, the owner-only controls,
//  the countdown's target and "Now and next"; and the plan edits the screens make (add bar, moving, shrinking with
//  undo). Pinned for en_GB. Android: `TripViewModelTest`, `TripRepositoryTest`.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let gb = Locale(identifier: "en_GB")
private let london = TimeZone(identifier: "Europe/London")!

private func at(_ day: String, _ minute: Int, _ zone: TimeZone = london) -> Date {
    TripTime.instant(day: day, minute: minute, zone: zone)!
}

@MainActor
@Suite struct TripViewModelTests {
    private let sunny = TripText.DayWeather(conditionName: "Clear", symbol: "sun.max.fill", high: "22°")

    @Test func dayHeadersReadDayDateAndWeather() {
        #expect(TripText.dayTitle(number: 2, day: "2026-06-02", locale: gb) == "Day 2 · Tue 2 Jun")
        #expect(TripText.dayTitle(number: 7, day: "2026-06-07", locale: gb) == "Day 7 · Sun 7 Jun")
        #expect(TripText.dayHeaderLabel(number: 2, day: "2026-06-07", weather: sunny, locale: gb)
                == "Day 2, Sunday 7 June, Clear, high 22°")
        #expect(TripText.dayHeaderLabel(number: 2, day: "2026-06-07", weather: nil, locale: gb) == "Day 2, Sunday 7 June")
        #expect(TripText.dayRange(first: "2026-06-01", last: "2026-06-09", locale: gb) == "Mon 1 – Tue 9 Jun")
        #expect(TripText.dayRange(first: "2026-05-30", last: "2026-06-02", locale: gb) == "Sat 30 May – Tue 2 Jun")
        #expect(TripText.dayRange(first: "2026-06-01", last: nil, locale: gb) == "Mon 1 Jun")
    }

    @Test func chipLabelsReadTheWholeDay() {
        #expect(TripText.dayLabel("2026-06-07", weather: sunny, locale: gb) == "Sunday 7 June, Clear, high 22°")
        #expect(TripText.dayLabel("2026-06-07", weather: nil, locale: gb) == "Sunday 7 June")
        #expect(TripText.weekday("2026-06-07", locale: gb) == "Sun")
        #expect(TripText.dayOfMonth("2026-06-07", locale: gb) == "7")
        #expect(TripText.shortDate("2026-06-02", locale: gb) == "2 Jun")
    }

    @Test func planLabelsJoinTimePlaceBookingAndCost() {
        let start = at("2026-06-02", 630), end = at("2026-06-02", 720)
        func label(end: Date? = nil, duration: Int? = nil, done: Bool = false, crossed: Bool = false) -> String {
            TripText.planLabel(name: "British Museum", start: start, end: end, durationMinutes: duration, zone: london,
                               placeName: "Great Russell Street", bookingRef: "ABC123", costMinor: 2400, currency: "GBP",
                               isChecked: done, isCrossedOut: crossed, locale: gb)
        }
        #expect(label(end: end) == "10:30 to 12:00, British Museum, Great Russell Street, booking ABC123, £24.00")
        #expect(label(duration: 90, done: true) == "10:30, 1 h 30 min, British Museum, Great Russell Street, booking ABC123, £24.00, done")
        #expect(label(crossed: true).hasSuffix(", crossed out"))
        #expect(TripText.planLabel(name: "Walk", start: nil, end: nil, durationMinutes: nil, zone: london, placeName: nil,
                                   bookingRef: nil, costMinor: nil, currency: nil, isChecked: false, isCrossedOut: false,
                                   locale: gb) == "Walk")
        #expect(TripText.planTime(start: start, end: end, durationMinutes: nil, zone: london, locale: gb) == "10:30–12:00")
        #expect(TripText.planTime(start: start, end: nil, durationMinutes: 90, zone: london, locale: gb) == "10:30 · 1 h 30 min")
        #expect(TripText.planTime(start: start, end: nil, durationMinutes: nil, zone: london, locale: gb) == "10:30")
        #expect(TripText.planDetails(placeName: "British Museum", bookingRef: "ABC123", costMinor: 2400, currency: "GBP",
                                     locale: gb) == "British Museum · Ref ABC123 · £24.00")
        #expect(TripText.duration(minutes: 120) == "2 h")
        #expect(TripText.duration(minutes: 45) == "45 min")
        #expect(TripText.planCount(0) == "No plans yet" && TripText.planCount(1) == "1 plan" && TripText.planCount(12) == "12 plans")
        let tokyo = TimeZone(identifier: "Asia/Tokyo")!
        #expect(TripText.yourTime(start, stopZone: london, deviceZone: tokyo, locale: gb) == "18:30 your time")
        #expect(TripText.yourTime(start, stopZone: london, deviceZone: london, locale: gb) == nil)
    }

    @Test func planOverlapNotesNameThePreviousPlan() {
        func plan(_ id: String, _ start: Int, _ end: Int, crossed: Bool = false) -> DayRowPlan {
            DayRowPlan(id: id, name: id, start: start, end: end, crossedOut: crossed)
        }
        // R6: X 09-10, Y 10-11, P 10:30-11:30.
        let r6 = [plan("X", 9 * 3600, 10 * 3600), plan("Y", 10 * 3600, 11 * 3600), plan("P", 10 * 3600 + 1800, 11 * 3600 + 1800)]
        #expect(TripDayRows.overlaps(r6) == ["P": "Overlaps Y"])
        // R12: B would start inside A.
        let r12 = [plan("A", 22 * 3600 + 1800, 24 * 3600 + 1800), plan("B", 23 * 3600 + 1800, 24 * 3600)]
        #expect(TripDayRows.overlaps(r12) == ["B": "Overlaps A"])
        // A crossed-out plan neither overlaps nor is overlapped.
        let crossed = [plan("A", 0, 7200), plan("B", 3600, 5400, crossed: true), plan("C", 7200, 9000)]
        #expect(TripDayRows.overlaps(crossed).isEmpty)
    }

    @Test func addBarTargetsTheSelectedDayOrIdeas() {
        let days = ["2026-06-01", "2026-06-02", "2026-06-03"]
        #expect(TripAddBar.targetDay(selected: "2026-06-02", days: days, ideasAtTop: false) == "2026-06-02")
        #expect(TripAddBar.targetDay(selected: "2026-06-02", days: days, ideasAtTop: true) == nil)
        #expect(TripAddBar.targetDay(selected: nil, days: days, ideasAtTop: false) == "2026-06-01")
        #expect(TripAddBar.targetDay(selected: "2026-06-09", days: days, ideasAtTop: false) == "2026-06-01")
        #expect(TripAddBar.targetDay(selected: nil, days: [], ideasAtTop: false) == nil)
        #expect(TripAddBar.placeholder(selected: "2026-06-02", days: days, ideasAtTop: false, locale: gb) == "Add a plan to 2 Jun…")
        #expect(TripAddBar.placeholder(selected: "2026-06-02", days: days, ideasAtTop: true, locale: gb) == "Add an idea…")
        #expect(TripAddBar.placeholder(selected: nil, days: [], ideasAtTop: false, locale: gb) == "Add an idea…")
    }

    @Test func freeTimeShowsFromFifteenMinutes() {
        func plan(_ id: String, _ start: Int, _ end: Int) -> DayRowPlan { DayRowPlan(id: id, name: id, start: start, end: end) }
        let plans = [plan("A", 36_000, 43_200), plan("B", 43_200 + 14 * 60, 50_000), plan("C", 50_000 + 15 * 60, 52_000),
                     plan("D", 52_000 + 90 * 60, 60_000)]
        #expect(TripDayRows.freeTime(plans) == ["B": 15, "C": 90])
        #expect(TripText.duration(minutes: 90) + " free" == "1 h 30 min free")
    }

    @Test func ownerOnlyControlsHideForMembers() {
        let owner = TripAccess(isShared: true, role: "owner")
        let personal = TripAccess(isShared: false, role: nil)
        let editor = TripAccess(isShared: true, role: "editor")
        let viewer = TripAccess(isShared: true, role: "viewer")
        for access in [owner, personal] { #expect(access.showsAddStop && access.showsStopMenu && access.canEdit && !access.showsOwnerOnlyNote) }
        #expect(!editor.showsAddStop && editor.showsOwnerOnlyNote && editor.canEdit && editor.allowsDrag && editor.showsAddBar)
        #expect(!viewer.showsAddStop && viewer.showsOwnerOnlyNote && !viewer.canEdit && !viewer.allowsDrag && !viewer.showsAddBar)
    }

    @Test func countdownTargetsTheFirstPlanOrMidnight() {
        let first = "2026-06-01"
        let nine = at(first, 540), eleven = at(first, 660)
        #expect(TripCountdown.target(firstDay: first, startsOnFirstDay: [eleven, nine], zone: london) == nine)
        #expect(TripCountdown.target(firstDay: first, startsOnFirstDay: [], zone: london) == at(first, 0))
        #expect(TripCountdown.target(firstDay: nil, startsOnFirstDay: [nine], zone: london) == nil)
        let days = ["2026-06-01", "2026-06-02", "2026-06-03"]
        let now = at("2026-05-30", 600)
        #expect(TripCountdown.phase(target: nine, days: days, today: "2026-05-30", now: now) == .before(nine))
        #expect(TripCountdown.phase(target: nine, days: days, today: "2026-06-02", now: at("2026-06-02", 600)) == .during(day: 2, of: 3))
        #expect(TripCountdown.phase(target: nine, days: days, today: "2026-06-04", now: at("2026-06-04", 600)) == .after)
        #expect(TripCountdown.phase(target: nil, days: [], today: "2026-06-02", now: now) == .after)
    }

    @Test func nowAndNextReadTheDay() {
        func plan(_ id: String, _ start: Int, _ end: Int?, crossed: Bool = false) -> TimedPlan {
            TimedPlan(id: id, name: id, start: at("2026-06-02", start), end: end.map { at("2026-06-02", $0) }, crossedOut: crossed)
        }
        let plans = [plan("Museum", 630, 720), plan("Lunch", 780, 840), plan("Dinner", 1140, 1140), plan("Struck", 700, 760, crossed: true)]
        let during = TripNowNext.compute(plans, now: at("2026-06-02", 660))
        #expect(during.current?.id == "Museum" && during.next?.id == "Lunch")
        #expect(TripNowNext.nowLine(during.current!, zone: london, locale: gb) == "Now · Museum · until 12:00")
        #expect(TripNowNext.nextLine(during.next!, zone: london, locale: gb) == "Next · Lunch · 13:00")
        // Between plans: only next. The end instant is not "now"; zero-length plans never are.
        let gap = TripNowNext.compute(plans, now: at("2026-06-02", 720))
        #expect(gap.current == nil && gap.next?.id == "Lunch")
        let dinner = TripNowNext.compute(plans, now: at("2026-06-02", 1140))
        #expect(dinner.current == nil && dinner.next == nil)
        #expect(TripNowNext.compute(plans, now: at("2026-06-02", 60)).next?.id == "Museum")
    }

    /// F4 §2: Directions on the Now and next card go to the "Next" plan's place, with the leg's mode.
    @Test func directionsGoToWhereTheNextPlanIs() {
        func plan(_ id: String, _ start: Int, _ end: Int) -> TimedPlan {
            TimedPlan(id: id, name: id, start: at("2026-06-02", start), end: at("2026-06-02", end))
        }
        let museum = TravelPoint(lat: 51.5194, lng: -0.127)
        let dishoom = TravelPoint(lat: 51.5128, lng: -0.1269)
        let plans = [plan("A1B2", 630, 720), plan("C3D4", 780, 840), plan("E5F6", 900, 960)]
        // The map's pins: lowercase ids; lunch is reached by transit, the Tower has no place.
        let pins = DayMap.pins([
            DayMapPlan(id: "a1b2", name: "Museum", point: museum, start: nil, checked: false, crossedOut: false,
                       travelModeToNext: "transit"),
            DayMapPlan(id: "c3d4", name: "Lunch", point: dishoom, start: nil, checked: false, crossedOut: false,
                       travelModeToNext: nil),
            DayMapPlan(id: "e5f6", name: "Tower", point: nil, start: nil, checked: false, crossedOut: false, travelModeToNext: nil),
        ], defaultMode: .walk)
        // Under way at the museum: lunch is next, by transit; its uppercase id finds the lowercase pin.
        let lunch = TripNowNext.directions(TripNowNext.compute(plans, now: at("2026-06-02", 660)), pins: pins)
        #expect(lunch?.id == "c3d4" && lunch?.point == dishoom && lunch?.modeIn == .transit)
        // Before the day: the museum, by the default.
        #expect(TripNowNext.directions(TripNowNext.compute(plans, now: at("2026-06-02", 60)), pins: pins)?.modeIn == .walk)
        // At lunch: the Tower is next and has no place.
        #expect(TripNowNext.directions(TripNowNext.compute(plans, now: at("2026-06-02", 800)), pins: pins) == nil)
        // After the day: nothing is next.
        #expect(TripNowNext.directions(TripNowNext.compute(plans, now: at("2026-06-02", 1000)), pins: pins) == nil)
    }

    @Test func planDragPayloadsAreLowercaseStrings() {
        let id = UUID()
        #expect(PlanDrag.payload(id) == "clearlist-plan:" + id.uuidString.lowercased())
        #expect(PlanDrag.plan(in: PlanDrag.payload(id)) == id)
        #expect(PlanDrag.plan(in: "something else") == nil)
    }

    @Test func costsParseAsWholeMinorUnits() {
        #expect(MinorUnits.parseExact("24", code: "GBP", locale: gb) == 2400)
        #expect(MinorUnits.parseExact("24.5", code: "GBP", locale: gb) == 2450)
        #expect(MinorUnits.parseExact("0.07", code: "GBP", locale: gb) == 7)
        #expect(MinorUnits.parseExact("24.123", code: "GBP", locale: gb) == nil)
        #expect(MinorUnits.parseExact("1500", code: "JPY", locale: gb) == 1500)
        #expect(MinorUnits.parseExact("1.5", code: "JPY", locale: gb) == nil)
        #expect(MinorUnits.parseExact("1.234", code: "KWD", locale: gb) == 1234)
        #expect(MinorUnits.parseExact("abc", code: "GBP", locale: gb) == nil)
        #expect(MinorUnits.parseExact("-3", code: "GBP", locale: gb) == nil)
        #expect(MinorUnits.plain(2450, code: "GBP", locale: gb) == "24.50")
        #expect(MinorUnits.plain(7, code: "GBP", locale: gb) == "0.07")
        #expect(MinorUnits.plain(1500, code: "JPY", locale: gb) == "1500")
    }
}

// MARK: - Edits

@MainActor
@Suite struct TripPlanEditsTests {
    private func makeStop() throws -> (ModelContext, ClearList) {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let stop = ClearList(name: "London", emoji: "🧭")
        stop.layout = TripLayout.itinerary
        stop.eventDate = TripTime.noon(day: "2026-06-01", zone: london)
        stop.eventEndDate = TripTime.noon(day: "2026-06-04", zone: london)
        context.insert(stop)
        return (context, stop)
    }

    private let days = ["2026-06-01", "2026-06-02", "2026-06-03", "2026-06-04"]

    @Test func theAddBarParsesATimedPlanIntoTheDay() throws {
        let (context, stop) = try makeStop()
        let plan = TripPlanEdits.addPlan(PlanTextParser.parse("10:30-12:00 Tower of London @ Tower Hill", locale: gb)!, day: "2026-06-02",
                                         to: stop, days: days, zone: london, in: context)
        #expect(plan?.name == "Tower of London")
        #expect(plan?.dayDate == "2026-06-02")
        #expect(plan?.startAt == at("2026-06-02", 630))
        #expect(plan?.durationMinutes == 90)
        #expect(plan?.notes == "📍 Tower Hill")
        #expect(TripPlanEdits.plans(of: stop, on: "2026-06-02").count == 1)
        #expect(TripPlanEdits.addPlan(PlanDraft(name: "  "), day: nil, to: stop, days: days, zone: london, in: context) == nil)
    }

    @Test func anIdeaRemembersATimeAndKeepsItWhenMovedToADay() throws {
        let (context, stop) = try makeStop()
        let idea = TripPlanEdits.addPlan(PlanDraft(name: "Dinner", startMinute: 1140), day: nil, to: stop, days: days, zone: london, in: context)!
        #expect(idea.dayDate == nil && idea.startAt == at("2026-06-01", 1140))
        #expect(TripPlanEdits.ideas(of: stop, days: days).map(\.name) == ["Dinner"])
        TripPlanEdits.move(idea, toDay: "2026-06-03", in: stop, zone: london)
        #expect(idea.dayDate == "2026-06-03" && idea.startAt == at("2026-06-03", 1140))
        TripPlanEdits.move(idea, toDay: nil, in: stop, zone: london)
        #expect(idea.dayDate == nil && idea.startAt == at("2026-06-03", 1140))
    }

    @Test func movingOntoADayReflowsLaterPlans() throws {
        let (context, stop) = try makeStop()
        let day = "2026-06-02"
        let x = TripPlanEdits.addPlan(PlanDraft(name: "X", startMinute: 540, durationMinutes: 60), day: day, to: stop, days: days, zone: london, in: context)!
        let y = TripPlanEdits.addPlan(PlanDraft(name: "Y", startMinute: 660, durationMinutes: 60), day: day, to: stop, days: days, zone: london, in: context)!
        // R5 shape: P (10:30, 60) arrives; Y starts inside it, so it moves to 11:30.
        let p = TripPlanEdits.addPlan(PlanDraft(name: "P", startMinute: 630, durationMinutes: 60), day: nil, to: stop, days: days, zone: london, in: context)!
        TripPlanEdits.move(p, toDay: day, in: stop, zone: london, enabled: true)
        #expect(x.startAt == at(day, 540) && p.startAt == at(day, 630) && y.startAt == at(day, 690))
        #expect(TripPlanEdits.plans(of: stop, on: day).map(\.name) == ["X", "P", "Y"])
    }

    @Test func reorderingTakesTheSlotAndPushesLaterPlans() throws {
        let (context, stop) = try makeStop()
        let day = "2026-06-02"
        let plans = ["A", "B", "C"].enumerated().map { index, name in
            TripPlanEdits.addPlan(PlanDraft(name: name, startMinute: 600 + index * 60, durationMinutes: 60), day: day, to: stop,
                                  days: days, zone: london, in: context)!
        }
        TripPlanEdits.reorder(day: day, in: stop, moving: plans[2], to: 0, zone: london, enabled: true)
        #expect(TripPlanEdits.plans(of: stop, on: day).map(\.name) == ["C", "A", "B"])
        #expect(plans[2].startAt == at(day, 600) && plans[0].startAt == at(day, 660) && plans[1].startAt == at(day, 720))
    }

    @Test func shrinkingTheRangeMovesPlansToIdeasAndUndoRestores() throws {
        let (context, stop) = try makeStop()
        let a = TripPlanEdits.addPlan(PlanDraft(name: "A"), day: "2026-06-01", to: stop, days: days, zone: london, in: context)!
        let b = TripPlanEdits.addPlan(PlanDraft(name: "B"), day: "2026-06-02", to: stop, days: days, zone: london, in: context)!
        let c = TripPlanEdits.addPlan(PlanDraft(name: "C"), day: "2026-06-04", to: stop, days: days, zone: london, in: context)!
        let oldStart = stop.eventDate, oldEnd = stop.eventEndDate
        stop.eventDate = TripTime.noon(day: "2026-06-02", zone: london)
        stop.eventEndDate = TripTime.noon(day: "2026-06-03", zone: london)
        let undo = TripPlanEdits.shrink(stop, oldDays: days, newDays: TripTree.days(of: stop, in: [stop]), oldStart: oldStart, oldEnd: oldEnd)
        #expect(undo?.message == "Moved 2 plans to Ideas")
        #expect(a.dayDate == nil && c.dayDate == nil && b.dayDate == "2026-06-02")
        TripPlanEdits.undo(undo!, on: stop)
        #expect(a.dayDate == "2026-06-01" && c.dayDate == "2026-06-04" && stop.eventDate == oldStart && stop.eventEndDate == oldEnd)
        // Growing moves nothing.
        #expect(TripPlanEdits.shrink(stop, oldDays: days, newDays: days + ["2026-06-05"], oldStart: oldStart, oldEnd: oldEnd) == nil)
    }

    // MARK: Review 2 fixes

    @Test func theLateLookupNeverOverwritesThePersonsOwnPick() throws {
        let (context, stop) = try makeStop()
        let plan = TripPlanEdits.addPlan(PlanTextParser.parse("Lunch @ Dishoom", locale: gb)!, day: nil, to: stop, days: days,
                                         zone: london, in: context)!
        let mine = Place(name: "Dishoom Covent Garden", latitude: 51.5, longitude: -0.12)
        plan.place = mine
        plan.notes = nil
        TripAddPlan.applyLateLookup(Place(name: "Dishoom Shoreditch", latitude: 51.52, longitude: -0.08), query: "Dishoom", to: plan)
        #expect(plan.place == mine, "a place picked meanwhile stays")
        let other = TripPlanEdits.addPlan(PlanTextParser.parse("Tea @ Fortnum", locale: gb)!, day: nil, to: stop, days: days,
                                          zone: london, in: context)!
        TripAddPlan.applyLateLookup(Place(name: "Fortnum & Mason", latitude: 51.5, longitude: -0.14), query: "Fortnum", to: other)
        #expect(other.place?.name == "Fortnum & Mason" && other.notes == nil)
    }

    @Test func aDraggedPlansPayloadIsNotAPlanName() throws {
        let (context, stop) = try makeStop()
        #expect(!TripAddPlan.submit(PlanDrag.payload(UUID()), day: nil, stop: stop, days: days, zone: london, context: context))
        #expect(TripPlanEdits.plans(of: stop).isEmpty)
    }

    @Test func onlyThePinLineGoesWhenAPlaceArrives() {
        #expect(TripPlanEdits.removingPlaceLine(from: "📍 Dishoom") == nil)
        #expect(TripPlanEdits.removingPlaceLine(from: "📍 Dishoom\nBook a table") == "Book a table")
        #expect(TripPlanEdits.removingPlaceLine(from: "Book a table") == "Book a table")
        #expect(TripPlanEdits.removingPlaceLine(from: "📍 Dishoom\nmine", query: "Other") == "📍 Dishoom\nmine")
        #expect(TripPlanEdits.removingPlaceLine(from: nil) == nil)
    }

    @Test func rezoningFollowsOnlyTheSubStopsThatInheritTheZone() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
        let context = ModelContext(container)
        let root = ClearList(name: "Tour", emoji: "🧭")
        root.layout = TripLayout.itinerary
        context.insert(root)
        let paris = Place(name: "Paris", latitude: 48.85, longitude: 2.35, timeZoneID: "Europe/Paris")
        var lists = [root]
        let inherits = TripTreeEdits.addStop(named: "Day trip", place: nil, firstDay: "2026-06-01", lastDay: "2026-06-02", under: root,
                                             lists: lists, in: context)!
        lists.append(inherits)
        let own = TripTreeEdits.addStop(named: "Paris", place: paris, firstDay: "2026-06-03", lastDay: "2026-06-04", under: root,
                                        lists: lists, in: context)!
        lists.append(own)
        let grandchild = TripTreeEdits.addStop(named: "Louvre", place: nil, firstDay: "2026-06-03", lastDay: "2026-06-03", under: own,
                                               lists: lists, in: context)!
        lists.append(grandchild)
        #expect(TripPlanEdits.inheritingDescendants(of: root, in: lists).map(\.id) == [inherits.id])
        func plan(_ list: ClearList, _ day: String, zone: TimeZone) -> ListItem {
            let item = TripPlanEdits.addPlan(PlanDraft(name: "P", startMinute: 600), day: day, to: list, days: [day], zone: zone, in: context)!
            return item
        }
        let parisZone = TimeZone(identifier: "Europe/Paris")!
        let a = plan(inherits, "2026-06-01", zone: london)
        let b = plan(own, "2026-06-03", zone: parisZone)
        let c = plan(grandchild, "2026-06-03", zone: parisZone)
        let aStart = a.startAt, bStart = b.startAt, cStart = c.startAt
        let tokyoZone = TimeZone(identifier: "Asia/Tokyo")!
        TripPlanEdits.rezone(root, in: lists, from: london, to: tokyoZone)
        #expect(a.startAt == at("2026-06-01", 600, tokyoZone), "an inheriting sub-stop keeps its wall-clock time")
        #expect(b.startAt == bStart && c.startAt == cStart, "a stop with its own zone, and what is under it, stay put")
        #expect(a.startAt != aStart)
    }

    @Test func moveEarlierAndLaterStepOneAmongTheDaysPlans() throws {
        let (context, stop) = try makeStop()
        let day = "2026-06-02"
        let plans = ["A", "B", "C"].enumerated().map { index, name in
            TripPlanEdits.addPlan(PlanDraft(name: name, startMinute: 600 + index * 60, durationMinutes: 60), day: day, to: stop,
                                  days: days, zone: london, in: context)!
        }
        #expect(!TripPlanEdits.shift(plans[0], by: -1, in: stop, zone: london, enabled: true), "the first can't go earlier")
        #expect(TripPlanEdits.shift(plans[0], by: 1, in: stop, zone: london, enabled: true))
        #expect(TripPlanEdits.plans(of: stop, on: day).map(\.name) == ["B", "A", "C"])
        #expect(TripPlanEdits.shift(plans[2], by: -1, in: stop, zone: london, enabled: true))
        #expect(TripPlanEdits.plans(of: stop, on: day).map(\.name) == ["B", "C", "A"])
        #expect(!TripPlanEdits.shift(plans[0], by: 1, in: stop, zone: london, enabled: true), "the last can't go later")
        let idea = TripPlanEdits.addPlan(PlanDraft(name: "Idea"), day: nil, to: stop, days: days, zone: london, in: context)!
        #expect(!TripPlanEdits.shift(idea, by: 1, in: stop, zone: london), "Ideas have no order to step in")
    }

    @Test func writingTouchesOnlyTheChangedSlots() throws {
        let (context, stop) = try makeStop()
        let day = "2026-06-02"
        let a = TripPlanEdits.addPlan(PlanDraft(name: "A", startMinute: 600, durationMinutes: 60), day: day, to: stop, days: days,
                                      zone: london, in: context)!
        let b = TripPlanEdits.addPlan(PlanDraft(name: "B", startMinute: 720, durationMinutes: 60), day: day, to: stop, days: days,
                                      zone: london, in: context)!
        // A start with a sub-second part (older data) must survive a write that doesn't name it.
        let fractional = at(day, 600).addingTimeInterval(0.4)
        a.startAt = fractional
        var slots = [a, b].map(TripPlanEdits.slot)
        slots[1].start = (slots[1].start ?? 0) + 3600
        TripPlanEdits.write(slots, changed: [b.id.uuidString], to: [a, b])
        #expect(a.startAt == fractional, "an unchanged plan isn't rewritten (nor truncated to whole seconds)")
        #expect(b.startAt == at(day, 780))
    }
}
