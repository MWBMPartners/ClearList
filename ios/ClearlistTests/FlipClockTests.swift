import Testing
import Foundation
import SwiftUI
@testable import Clearlist

@Suite struct FlipClockTests {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private func face(_ seconds: TimeInterval, showsSeconds: Bool = true) -> FlipClockFace? {
        FlipClockFace(to: now.addingTimeInterval(seconds), now: now, showsSeconds: showsSeconds)
    }
    private func clock(_ h: Int, _ m: Int, _ s: Int) -> FlipClockFace? { face(TimeInterval(h * 3600 + m * 60 + s)) }

    @Test func finalDayShowsHoursMinutesSecondsAndNoDays() {
        let f = clock(7, 0, 5)
        #expect(f?.groups.map(\.unit) == [.hours, .minutes, .seconds])
        #expect(f?.text == "07:00:05")
    }

    @Test func aDayOrMoreShowsDaysHoursMinutes() {
        #expect(face(3 * 86_400 + 2 * 3_600 + 30 * 60 + 59)?.text == "03:02:30")
        #expect(face(3 * 86_400)?.groups.map(\.unit) == [.days, .hours, .minutes])
        #expect(face(120 * 86_400)?.groups.first?.digits == [1, 2, 0])
    }

    @Test func lowFrequencyDropsSeconds() {
        #expect(face(7 * 3_600 + 5, showsSeconds: false)?.groups.map(\.unit) == [.hours, .minutes])
    }

    @Test func zeroAndPastHaveNoFace() {
        #expect(face(0) == nil)
        #expect(face(-30) == nil)
        #expect(face(0.4) == nil)
        #expect(face(1)?.text == "00:00:01")
    }

    @Test func secondTickFlipsOnlyTheOnesCard() {
        let flips = clock(12, 34, 18)!.flippingCards(from: clock(12, 34, 19))
        #expect(flips == ["seconds.0"])
    }

    @Test func minuteRolloverFlipsMinutesAndBothSecondsCards() {
        // 12:34:00 -> 12:33:59
        let flips = clock(12, 33, 59)!.flippingCards(from: clock(12, 34, 0))
        #expect(flips == ["minutes.0", "seconds.1", "seconds.0"])
    }

    @Test func tenSecondsFlipsTwoCards() {
        // 00:00:10 -> 00:00:09: tens 1->0, ones 0->9
        #expect(clock(0, 0, 9)!.flippingCards(from: clock(0, 0, 10)) == ["seconds.1", "seconds.0"])
    }

    @Test func dayBoundaryHidesDaysAndShowsSeconds() {
        let before = face(86_400)!
        #expect(before.text == "01:00:00")
        #expect(before.groups.map(\.unit) == [.days, .hours, .minutes])
        let after = face(86_399)!
        #expect(after.text == "23:59:59")
        #expect(after.groups.map(\.unit) == [.hours, .minutes, .seconds])
        // Hours, minutes flip; seconds are new and days are gone, neither flips.
        #expect(after.flippingCards(from: before) == ["hours.1", "hours.0", "minutes.1", "minutes.0"])
    }

    @Test func noPreviousFaceFlipsNothing() {
        #expect(clock(1, 2, 3)!.flippingCards(from: nil).isEmpty)
    }

    @Test func rolloverToZeroEndsTheFace() {
        #expect(clock(0, 0, 1) != nil)
        #expect(face(0) == nil)
    }

    @Test func reduceMotionCrossFades() {
        #expect(FlipClockMotion.resolve(reduceMotion: true) == .crossFade)
        #expect(FlipClockMotion.resolve(reduceMotion: false) == .flip)
        #expect(FlipClockMotion.flipDuration == 0.35)
    }

    @Test func pulsesOnlyThroughTheFinalTenSeconds() {
        #expect(FlipClockMotion.pulses(secondsLeft: 10, reduceMotion: false))
        #expect(FlipClockMotion.pulses(secondsLeft: 0.5, reduceMotion: false))
        #expect(!FlipClockMotion.pulses(secondsLeft: 11, reduceMotion: false))
        #expect(!FlipClockMotion.pulses(secondsLeft: 0, reduceMotion: false))
        #expect(!FlipClockMotion.pulses(secondsLeft: 5, reduceMotion: true))
    }

    @Test func scheduleKeepsItsCadence() {
        let event = now.addingTimeInterval(2 * 86_400 + 2)
        // Far out: each minute. Final day: each second. Low frequency: each minute to the end.
        let far = Array(CountdownSchedule(date: event).entries(from: now, mode: .normal).prefix(3))
        #expect(far.map { $0.timeIntervalSince(now) } == [0, 2, 62])
        let finalDay = event.addingTimeInterval(-10.5)
        let seconds = Array(CountdownSchedule(date: event).entries(from: finalDay, mode: .normal).prefix(3))
        #expect(seconds.map { event.timeIntervalSince($0) } == [10.5, 10, 9])
        let quiet = Array(CountdownSchedule(date: event).entries(from: event.addingTimeInterval(-100), mode: .lowFrequency).prefix(3))
        #expect(quiet.map { event.timeIntervalSince($0) } == [100, 60, 0])
    }

    @Test func liveActivityRunsInsideActivityKitsEightHours() {
        #expect(EventCountdownWindow.isOpen(eventDate: now.addingTimeInterval(8 * 3_600), now: now))
        #expect(!EventCountdownWindow.isOpen(eventDate: now.addingTimeInterval(8 * 3_600 + 1), now: now))
        #expect(!EventCountdownWindow.isOpen(eventDate: now, now: now))
        let picked = EventCountdownWindow.soonest([(id: "far", date: now.addingTimeInterval(9 * 3_600)),
                                                   (id: "b", date: now.addingTimeInterval(7_200)),
                                                   (id: "a", date: now.addingTimeInterval(600))], now: now)
        #expect(picked?.id == "a")
        #expect(EventCountdownWindow.soonest([(id: "far", date: now.addingTimeInterval(9 * 3_600))], now: now) == nil)
    }

    @Test func spokenTextSpellsUnitsOut() {
        #expect(clock(5, 12, 3)?.spokenText == "5 hours, 12 minutes, 3 seconds")
        #expect(clock(1, 1, 1)?.spokenText == "1 hour, 1 minute, 1 second")
        #expect(face(2 * 86_400 + 14 * 3_600 + 5 * 60)?.spokenText == "2 days, 14 hours, 5 minutes")
        #expect(face(120 * 86_400)?.spokenText == "120 days, 0 hours, 0 minutes")
        #expect(face(7 * 3_600 + 5, showsSeconds: false)?.spokenText == "7 hours, 0 minutes")
        #expect(EventText.spokenCountdown(to: now.addingTimeInterval(5 * 3_600 + 12 * 60 + 3), now: now) == "5 hours, 12 minutes, 3 seconds")
        #expect(EventText.spokenCountdown(to: now, now: now) == nil)
    }

    // MARK: Live Activity planner

    private func event(_ id: String, in seconds: TimeInterval, name: String = "Trip", hex: String = "#FFCC00") -> EventCountdownEvent {
        EventCountdownEvent(id: id, name: name, emoji: "🧳", accentColorHex: hex, date: now.addingTimeInterval(seconds))
    }
    private func running(_ activity: String, _ e: EventCountdownEvent) -> EventCountdownPlanner.Running {
        .init(activityID: activity, event: e)
    }

    @Test func plannerStartsForTheSoonestEventInsideTheWindow() {
        let plan = EventCountdownPlanner.plan(events: [event("far", in: 9 * 3_600), event("b", in: 7_200), event("a", in: 600)], running: [], now: now)
        #expect(plan.start?.id == "a" && plan.end.isEmpty && plan.update == nil)
    }

    @Test func plannerEndsWhenNothingQualifiesOrAnotherListIsSoonest() {
        let old = event("a", in: 600)
        #expect(EventCountdownPlanner.plan(events: [], running: [running("x", old)], now: now).end == ["x"])
        #expect(EventCountdownPlanner.plan(events: [event("a", in: -5)], running: [running("x", old)], now: now).end == ["x"])
        let other = EventCountdownPlanner.plan(events: [event("b", in: 300), old], running: [running("x", old)], now: now)
        #expect(other.end == ["x"] && other.start?.id == "b")
    }

    @Test func plannerUpdatesWhenTheDateMovesAndLeavesAnUnchangedOneAlone() {
        let was = event("a", in: 600)
        let moved = event("a", in: 900)
        let update = EventCountdownPlanner.plan(events: [moved], running: [running("x", was)], now: now)
        #expect(update.update?.activityID == "x" && update.update?.date == moved.date && update.end.isEmpty && update.start == nil)
        #expect(EventCountdownPlanner.plan(events: [was], running: [running("x", was)], now: now) == .init())
    }

    @Test func plannerRestartsWhenTheFixedAttributesDiffer() {
        let was = event("a", in: 600)
        for changed in [event("a", in: 600, name: "Renamed"), event("a", in: 600, hex: "#5856D6")] {
            let plan = EventCountdownPlanner.plan(events: [changed], running: [running("x", was)], now: now)
            #expect(plan.end == ["x"] && plan.start == changed && plan.update == nil)
        }
    }

    // MARK: Contrast

    @Test func readableAccentReachesThreeToOne() {
        #expect(AccentContrast.ratio("#FFCC00", "#FFFFFF") < 3)
        for hex in ["#FFCC00", "#FF9500", "#34C759", "#5856D6", "#000080", "#FFFF00"] {
            #expect(AccentContrast.ratio(AccentContrast.readable(hex, on: "#FFFFFF"), "#FFFFFF") >= 3, "\(hex) on white")
            #expect(AccentContrast.ratio(AccentContrast.readable(hex, on: "#000000"), "#000000") >= 3, "\(hex) on black")
        }
        #expect(AccentContrast.readable("#5856D6", on: "#FFFFFF") == "#5856D6")
    }

    #if canImport(UIKit)
    /// The digits' colour (the list's ink) against the card, resolved per mode, for the
    /// lightest and darkest palette colours in every style.
    @Test func digitInkReachesThreeToOneOnTheCardInEveryStyle() {
        func resolved(_ color: Color, _ dark: Bool) -> String {
            let ui = UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: dark ? .dark : .light))
            var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
            ui.getRed(&r, green: &g, blue: &b, alpha: &a)
            return AccentContrast.hex((Double(r), Double(g), Double(b)))
        }
        for style in AppStyle.allCases {
            let theme = Theme.theme(for: style)
            for hex in ["#FFCC00", "#FF9500", "#34C759", "#5856D6", "#007AFF", "#FF2D55"] {
                for dark in [false, true] {
                    let ratio = AccentContrast.ratio(resolved(theme.listColors(hex).ink, dark), resolved(theme.surface, dark))
                    #expect(ratio >= 3, "\(style) \(hex) dark=\(dark): \(ratio)")
                }
            }
        }
    }
    #endif
}
