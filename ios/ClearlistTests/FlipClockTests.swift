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

    @Test func liveActivityRunsOnlyInTheFinalHour() {
        #expect(EventCountdownWindow.isOpen(eventDate: now.addingTimeInterval(3_600), now: now))
        #expect(!EventCountdownWindow.isOpen(eventDate: now.addingTimeInterval(3_601), now: now))
        #expect(!EventCountdownWindow.isOpen(eventDate: now, now: now))
        let picked = EventCountdownWindow.soonest([(id: "far", date: now.addingTimeInterval(7_200)),
                                                   (id: "b", date: now.addingTimeInterval(1_800)),
                                                   (id: "a", date: now.addingTimeInterval(600))], now: now)
        #expect(picked?.id == "a")
        #expect(EventCountdownWindow.soonest([(id: "far", date: now.addingTimeInterval(7_200))], now: now) == nil)
    }
}
